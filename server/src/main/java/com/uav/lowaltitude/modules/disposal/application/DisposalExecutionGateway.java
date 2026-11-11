package com.uav.lowaltitude.modules.disposal.application;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.uav.lowaltitude.integration.device.DeviceProtocolCodes;
import com.uav.lowaltitude.integration.device.countermeasure.Countermeasure4ChCodec;
import com.uav.lowaltitude.modules.device.application.Countermeasure4ChControlService;
import com.uav.lowaltitude.modules.device.application.LingyunControlService;
import com.uav.lowaltitude.modules.device.domain.MqttConfiguration.Binding;
import com.uav.lowaltitude.modules.device.infrastructure.DeviceRepository;
import com.uav.lowaltitude.modules.device.infrastructure.MqttRepository;
import com.uav.lowaltitude.integration.mqtt.LingyunControlEnvelope;
import com.uav.lowaltitude.modules.disposal.domain.DisposalPolicy;
import com.uav.lowaltitude.modules.disposal.domain.CountermeasureMode;
import com.uav.lowaltitude.modules.disposal.domain.DisposalRules;
import com.uav.lowaltitude.modules.disposal.infrastructure.DisposalRepository;
import com.uav.lowaltitude.platform.api.ApiException;
import com.uav.lowaltitude.platform.security.AuthUser;

/**
 * 通往协作者 A 设备控制面的唯一出口。B 不自己拼协议、不自己发 MQTT，只调 A 的 enqueue（决策 13-3）。
 *
 * A 的拒绝**分四种**（决策 13-14 / 13-22），因为补救的人不同：设备本身没能力要换设备、
 * 指令码未开通要等厂家、没登记 MQTT 运维补一条就行、设备离线是现场的事。
 * 压成"不可用"一个码，运维会把自己五分钟能修的事当成厂家的事一直挂着。
 *
 * A 已按协议 A/B 附录开通 dec/ifr/bsc（500xx/600xx/70001）。family() 仍返回 null 的码
 * （例如协议标明「未有真实设备」的 50000）继续走 PROTOCOL_NOT_OPENED。
 * 四种处置动作要真正 enqueue，还须绑定同族 MQTT 设备且在线；类型不符由 A 以 400 原样透出（13-14）。
 * 四通道走 A 的原生 TCP 设置；反制可选择迫降/驱离，独立 DISPERSAL/DECOY 动作不走该通道。
 */
@Component
public class DisposalExecutionGateway {
    /** 设备侧没有自动执行能力（所选设备不是四通道协议等）。 */
    public static final String EVENT_NO_CAPABILITY = "DEVICE_CONTROL_UNAVAILABLE";
    /** 指令码在 A 的协议面尚未开通。 */
    public static final String EVENT_PROTOCOL_NOT_OPENED = "PROTOCOL_NOT_OPENED";
    /** 设备未登记凌云 MQTT。 */
    public static final String EVENT_NOT_BOUND = "DEVICE_NOT_BOUND";
    /** 设备未启用或不在线。 */
    public static final String EVENT_OFFLINE = "DEVICE_OFFLINE";

    private final LingyunControlService control;
    private final Countermeasure4ChControlService countermeasure;
    private final MqttRepository mqtt;
    private final DeviceRepository devices;
    private final DisposalRepository disposals;

    public DisposalExecutionGateway(LingyunControlService control, Countermeasure4ChControlService countermeasure,
                                    MqttRepository mqtt, DeviceRepository devices, DisposalRepository disposals) {
        this.control = control; this.countermeasure = countermeasure; this.mqtt = mqtt; this.devices = devices;
        this.disposals = disposals;
    }

    /** 设备是否已登记凌云 MQTT 绑定；停止路径据此区分 NOT_BOUND 与 UNAVAILABLE（停止路径仍是二分，13-11）。 */
    public boolean bound(String deviceId) {
        if (deviceId == null) return false;
        Binding binding = mqtt.binding(deviceId, false);
        return binding != null;
    }

    /**
     * 经协议 B 下发一条处置指令。
     *
     * **四种受阻原因一律先自检，不靠捕获 A 的异常。** 原因是硬的：A 的 enqueue 带 @Transactional，
     * 它在我的事务里抛异常会把整个事务标成 rollback-only——即使我 catch 住，随后写的"受阻事件"
     * 也提交不了，最终以 UnexpectedRollbackException 变成 500。也就是说"捕获后记事件"这条路根本走不通。
     * 先检查再调用，则正常路径上 A 根本不会抛，事件能踏实落库。
     *
     * 自检用的是 A 自己的公开判据（family 映射、绑定表、设备行），不复制它的规则：
     * 判据变了这里会跟着变，不会各说各话。
     *
     * 仍然可能抛：A 还有别的拒绝理由（指令码与设备类型不匹配、参数非法等）。那些是请求本身的问题，
     * 不是"设备侧受阻"，原样上抛让调用方看见真实原因，也不该记进授权的事件流（13-14）。
     */
    public Result dispatch(String deviceId, String idempotencyKey, String authorizationId, DisposalPolicy policy,
                           String actionType, Map<String, Object> operationParams, String reason) {
        DisposalPolicy.Command command = command(authorizationId, policy, actionType);
        // 顺序有意：先判"指令码开没开通"。它一旦没开通，补绑定、把设备弄上线都没用——
        // 先报 NOT_BOUND 会把运维支去做一件做完仍然执行不了的事。三条各自独立成立时，报最靠前那条。
        // ① 指令码在 A 的协议面还没开通——补救方是厂家。已开通的 60002/60003/70001/50002 会落到后面两刀。
        if (LingyunControlEnvelope.family(command.operationCmd()) == null) {
            return new Rejected(EVENT_PROTOCOL_NOT_OPENED, "DEVICE_CONTROL_UNAVAILABLE",
                    "指令码 " + command.operationCmd() + " 对应的设备类型缩写尚未确认，协议面未开通，不能下发");
        }
        // ② 设备没登记凌云 MQTT——补救方是运维。
        if (!bound(deviceId)) {
            return new Rejected(EVENT_NOT_BOUND, "DEVICE_NOT_BOUND", "该设备未登记 MQTT，不能按协议 B 下发处置指令");
        }
        // ③ 设备未启用或不在线——补救方是现场。
        Map<String, Object> device = devices.find(deviceId);
        if (device != null && !operable(device)) {
            return new Rejected(EVENT_OFFLINE, "DEVICE_OFFLINE", "设备未启用或不在线，暂不能下发处置指令");
        }
        if (command.operationType()!=0 && knownFault(device)) return fault();
        if (command.operationType()!=0 && devices.hasActiveWork(deviceId)) return busy();
        String commandId = control.enqueue(deviceId, idempotencyKey, authorizationId, command.operationType(),
                command.operationCmd(), operationParams, reason);
        return new Accepted(commandId);
    }

    /** 链式自动下发：用既定执行人，不读当前会话。自检顺序与 {@link #dispatch} 相同。 */
    public Result dispatchAs(AuthUser user, String deviceId, String idempotencyKey, String authorizationId,
                             DisposalPolicy policy, String actionType, Map<String, Object> operationParams, String reason) {
        DisposalPolicy.Command command = command(authorizationId, policy, actionType);
        if (LingyunControlEnvelope.family(command.operationCmd()) == null) {
            return new Rejected(EVENT_PROTOCOL_NOT_OPENED, "DEVICE_CONTROL_UNAVAILABLE",
                    "指令码 " + command.operationCmd() + " 对应的设备类型缩写尚未确认，协议面未开通，不能下发");
        }
        if (!bound(deviceId)) {
            return new Rejected(EVENT_NOT_BOUND, "DEVICE_NOT_BOUND", "该设备未登记 MQTT，不能按协议 B 下发处置指令");
        }
        Map<String, Object> device = devices.find(deviceId);
        if (device != null && !operable(device)) {
            return new Rejected(EVENT_OFFLINE, "DEVICE_OFFLINE", "设备未启用或不在线，暂不能下发处置指令");
        }
        if (command.operationType()!=0 && knownFault(device)) return fault();
        if (command.operationType()!=0 && devices.hasActiveWork(deviceId)) return busy();
        String commandId = control.enqueueUnchecked(user, deviceId, idempotencyKey, authorizationId,
                command.operationType(), command.operationCmd(), operationParams, reason);
        return new Accepted(commandId);
    }

    /**
     * 经四通道网络控制器下发。反制优先使用申请时的模式；旧 COUNTERMEASURE→0x0F、JAMMING→0x0D。
     * DISPERSAL/DECOY 不是该设备的能力，400 且不发射。
     */
    public Result dispatch4ch(String deviceId, String idempotencyKey, String authorizationId, String actionType,
                              String reason) {
        if (DisposalRules.DISPERSAL.equals(actionType) || DisposalRules.DECOY.equals(actionType))
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
                    "所选动作不属于四通道反制设备能力，请使用反制动作并选择迫降或驱离");
        Map<String, Object> device = devices.find(deviceId);
        if (device == null)
            throw new ApiException(HttpStatus.NOT_FOUND, "DEVICE_NOT_FOUND", "设备不存在");
        if (!DeviceProtocolCodes.COUNTERMEASURE_TCP_4CH_V2_0.equals(String.valueOf(device.get("protocol_code"))))
            return noCapability(DisposalRules.COUNTERMEASURE_4CH);
        if (!operable(device))
            return new Rejected(EVENT_OFFLINE, "DEVICE_OFFLINE", "设备未启用或不在线，暂不能下发处置指令");
        if (knownFault(device)) return fault();
        if (devices.hasActiveWork(deviceId)) return busy();
        if (disposals.deviceRunningOther(deviceId, authorizationId)) return running();
        int mask = mask(authorizationId, actionType);
        String commandId = countermeasure.enqueue(deviceId, idempotencyKey, authorizationId,
                Countermeasure4ChControlService.ACTION_MASK, null, mask, reason);
        return new Accepted(commandId);
    }

    public Result dispatch4chAs(AuthUser user, String deviceId, String idempotencyKey, String authorizationId,
                                String actionType, String reason) {
        if (DisposalRules.DISPERSAL.equals(actionType) || DisposalRules.DECOY.equals(actionType))
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
                    "所选动作不属于四通道反制设备能力，请使用反制动作并选择迫降或驱离");
        Map<String, Object> device = devices.find(deviceId);
        if (device == null)
            throw new ApiException(HttpStatus.NOT_FOUND, "DEVICE_NOT_FOUND", "设备不存在");
        if (!DeviceProtocolCodes.COUNTERMEASURE_TCP_4CH_V2_0.equals(String.valueOf(device.get("protocol_code"))))
            return noCapability(DisposalRules.COUNTERMEASURE_4CH);
        if (!operable(device))
            return new Rejected(EVENT_OFFLINE, "DEVICE_OFFLINE", "设备未启用或不在线，暂不能下发处置指令");
        if (knownFault(device)) return fault();
        if (devices.hasActiveWork(deviceId)) return busy();
        if (disposals.deviceRunningOther(deviceId, authorizationId)) return running();
        int mask = mask(authorizationId, actionType);
        String commandId = countermeasure.enqueueUnchecked(user, deviceId, idempotencyKey, authorizationId,
                Countermeasure4ChControlService.ACTION_MASK, null, mask, reason);
        return new Accepted(commandId);
    }

    /** 只读申请时保存的模式，执行参数不能覆盖审批内容。旧授权继续原动作/策略映射。 */
    private CountermeasureMode mode(String authorizationId, String actionType) {
        var row = disposals.findUnlocked(authorizationId);
        return CountermeasureMode.parse(row == null ? null : row.countermeasureMode(), actionType);
    }

    private DisposalPolicy.Command command(String authorizationId, DisposalPolicy policy, String actionType) {
        CountermeasureMode mode = mode(authorizationId, actionType);
        return mode == null ? policy.command(actionType) : mode.command();
    }

    private int mask(String authorizationId, String actionType) {
        CountermeasureMode mode = mode(authorizationId, actionType);
        return mode != null ? mode.mask() : DisposalRules.JAMMING.equals(actionType)
                ? Countermeasure4ChCodec.MASK_DRIVE_AWAY : Countermeasure4ChCodec.MASK_FORCE_LAND;
    }

    /** 停止：四通道尝试全关 0x00。不根据凌云 MQTT 绑定判断。失败只记事件，由调用方决定授权结局。 */
    public Result stop4ch(AuthUser user, String deviceId, String idempotencyKey, String authorizationId, String reason) {
        Map<String, Object> device = devices.find(deviceId);
        if (device == null)
            return noCapability(DisposalRules.COUNTERMEASURE_4CH);
        if (!DeviceProtocolCodes.COUNTERMEASURE_TCP_4CH_V2_0.equals(String.valueOf(device.get("protocol_code"))))
            return noCapability(DisposalRules.COUNTERMEASURE_4CH);
        if (!operable(device))
            return new Rejected(EVENT_OFFLINE, "DEVICE_OFFLINE", "设备未启用或不在线，无法下发全关");
        String stopReason=reason == null || reason.isBlank() ? "处置停止：四通道全关" : reason;
        String commandId = user == null
                ? countermeasure.enqueuePredictionStop(deviceId,idempotencyKey,authorizationId,stopReason)
                : countermeasure.enqueueUnchecked(user, deviceId, idempotencyKey, authorizationId,
                    Countermeasure4ChControlService.ACTION_MASK, null, Countermeasure4ChCodec.MASK_ALL_OFF,stopReason);
        return new Accepted(commandId);
    }

    /**
     * 申请时就把明显用不了的设备挡下（BUG-03 / ZT-18）：停用、离线、状态未知、上报工作异常或故障。
     * 不然要等批准后执行才失败，而这条已批准的授权还会把同一事件的新申请挡到过期。
     * 设备忙不在此列——那是一时的，批准后多半已空出来，执行时仍会再查一遍。
     * 设备不存在或不在本人设备范围内时，申请阶段即拒绝，不能占用一条无权执行的授权。
     */
    public String requestBlockReason(String deviceId) {
        Map<String, Object> device = deviceId == null || deviceId.isBlank() ? null : devices.find(deviceId.trim());
        return device == null ? "设备不存在或不在当前可用范围内" : unavailableReason(device);
    }

    /** 设备为什么现在不能用来处置；能用时返回 null。文案直接给值班员看。 */
    public static String unavailableReason(Map<String, Object> device) {
        Object enabled = device.get("enabled");
        boolean on = enabled instanceof Boolean b ? b : enabled != null && Boolean.parseBoolean(String.valueOf(enabled));
        if (!on) return "所选设备已停用，不能用它申请处置。请换一台在用的设备。";
        String connectivity = String.valueOf(device.get("connectivity"));
        if ("OFFLINE".equals(connectivity)) return "所选设备当前离线，不能用它申请处置。请换一台在线的设备。";
        if ("ABNORMAL".equals(connectivity))
            return "所选设备上报工作异常（故障），不能用它申请处置。请换一台正常的设备，或等设备恢复后再申请。";
        if (!"ONLINE".equals(connectivity))
            return "所选设备还没有上报状态，确认不了能不能用，不能用它申请处置。请换一台在线的设备。";
        if (knownFault(device)) return "所选设备上报故障，不能用它申请处置。请换一台正常的设备，或等设备修好后再申请。";
        return null;
    }

    private static boolean operable(Map<String, Object> device) {
        Object enabled = device.get("enabled");
        boolean on = enabled instanceof Boolean b ? b : enabled != null && Boolean.parseBoolean(String.valueOf(enabled));
        return on && "ONLINE".equals(String.valueOf(device.get("connectivity")));
    }

    private static boolean knownFault(Map<String,Object> device) {
        return device!=null && "BAD".equals(device.get("health_code"));
    }

    private static Rejected busy() {
        return new Rejected("DEVICE_BUSY", "DEVICE_BUSY", "设备仍有未完成的指令或调测任务，本次未下发；请等待设备任务结束后重试");
    }

    /**
     * 设备正为另一条授权开着（反制中，新-20）。同一台设备上再下发会改掉对方的输出，到时关闭也会把这次一起关掉，
     * 所以和指令在途一样算忙；转干扰在自己来源反制开着的设备上切换输出，不算。
     */
    private static Rejected running() {
        return new Rejected("DEVICE_BUSY", "DEVICE_BUSY",
                "这台反制设备正在执行另一条反制，本次没有下发；等那条反制到时自动关闭或急停后再执行");
    }

    private static Rejected fault() {
        return new Rejected("DEVICE_FAULT","DEVICE_NOT_OPERABLE","设备已上报故障，不能下发启动指令");
    }

    /** 所选设备不能走该通道自动执行。 */
    public static Rejected noCapability(String channel) {
        return new Rejected(EVENT_NO_CAPABILITY, "DEVICE_CONTROL_UNAVAILABLE",
                "该通道（" + channel + "）所选设备不是四通道网络控制器，不能自动执行");
    }

    /** 下发结果。Accepted 才允许把授权推进到 EXECUTING。 */
    public sealed interface Result permits Accepted, Rejected { }

    public record Accepted(String commandId) implements Result { }

    /** eventKind 进事件流并据此推导 execution_block_reason；errorCode 是给调用方的 HTTP 错误码。 */
    public record Rejected(String eventKind, String errorCode, String detail) implements Result { }

    public static boolean deviceChannel(String channel) {
        return DisposalRules.LINGYUN_B.equals(channel) || DisposalRules.COUNTERMEASURE_4CH.equals(channel);
    }
}
