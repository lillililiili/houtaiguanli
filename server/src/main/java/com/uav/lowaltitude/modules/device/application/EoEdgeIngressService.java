package com.uav.lowaltitude.modules.device.application;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.uav.lowaltitude.integration.mqtt.EoEdgeEnvelope;
import com.uav.lowaltitude.modules.device.domain.EoEdgeConfiguration.Binding;
import com.uav.lowaltitude.modules.device.infrastructure.EoEdgeRepository;
import com.uav.lowaltitude.modules.device.infrastructure.MqttRepository;
import com.uav.lowaltitude.platform.time.AppClock;

@Service
public class EoEdgeIngressService {
    private final EoEdgeRepository edges;
    private final MqttRepository mqtt;
    private final AppClock clock;
    private final ObjectMapper json;
    @org.springframework.beans.factory.annotation.Value("${app.eo-edge.heartbeat-timeout-millis:3000}")
    private long heartbeatTimeout = 3000;
    @org.springframework.beans.factory.annotation.Value("${app.eo-edge.camera-max-age-millis:30000}")
    private long cameraMaxAge = 30000;

    public EoEdgeIngressService(EoEdgeRepository edges, MqttRepository mqtt, AppClock clock, ObjectMapper json) {
        this.edges = edges; this.mqtt = mqtt; this.clock = clock; this.json = json;
    }

    @Transactional
    public void receive(String broker, String owner, String topic, byte[] bytes, int packet, int qos, boolean retained,
                        boolean duplicate, long receivedAt) {
        if (!mqtt.fence(broker, owner, clock.nowMillis())) throw new IllegalStateException("MQTT_LEASE_LOST");
        var config = mqtt.broker(broker, false);
        if (config == null || !config.enabled()) throw new IllegalStateException("MQTT_DISABLED");
        Binding binding = null;
        String outcome = "REJECTED", reason;
        String inboxId = null;
        try {
            EoEdgeEnvelope m = EoEdgeEnvelope.decode(topic, bytes);
            binding = edges.bindingByExternal(m.edgeId(), m.deviceId(), true);
            if (binding == null) {
                var passive = edges.videoStatus().lock(m.edgeId(), m.deviceId());
                if (passive == null) throw new EoEdgeEnvelope.Rejected("DEVICE_NOT_REGISTERED");
                if (!"live".equals(config.sourceMode()) || !broker.equals(passive.brokerId()))
                    throw new EoEdgeEnvelope.Rejected("SOURCE_MODE_MISMATCH");
                try {
                    var result = receiveStatus(passive, m, topic, packet, qos, retained, duplicate, receivedAt);
                    outcome = result.outcome();
                    reason = result.reason();
                } catch (EoEdgeEnvelope.Rejected ex) { reason = ex.getMessage(); }
                mqtt.diagnostic(broker, passive.deviceId(), topic, m.hash(), receivedAt, outcome, reason);
                return;
            }
            if (!binding.enabled()) throw new EoEdgeEnvelope.Rejected("DEVICE_DISABLED");
            if (!binding.sourceMode().equals(config.sourceMode()) || !binding.brokerId().equals(broker))
                throw new EoEdgeEnvelope.Rejected("SOURCE_MODE_MISMATCH");
            if (retained) throw new EoEdgeEnvelope.Rejected("RETAINED_NOT_REALTIME");
            if (qos != 1) throw new EoEdgeEnvelope.Rejected("QOS1_REQUIRED");
            if (m.timestamp()>receivedAt) throw new EoEdgeEnvelope.Rejected("REPORT_TIME_IN_FUTURE");
            if (!m.supported()) throw new EoEdgeEnvelope.Rejected("PROTOCOL_EVENT_UNSUPPORTED");
            boolean repeated = mqtt.transportDuplicate(broker, packet, topic, m.hash(), duplicate);
            var before = edges.monitoringEvents().lock(binding.opsDeviceId());
            if (repeated) {
                outcome = "DUPLICATE"; reason = "MQTT_REDELIVERY";
            } else if ("HeartBeat".equals(m.event())) {
                if (m.codeStatus() != 200) {
                    outcome = "REJECTED"; reason = "HEARTBEAT_FAILED";
                } else if (("live".equals(binding.sourceMode()) && m.timestamp() <= receivedAt - heartbeatTimeout)
                        || !edges.advanceReportWatermark(binding.opsDeviceId(), m.event(), m.timestamp())) {
                    outcome = "IGNORED"; reason = "STALE_HEARTBEAT";
                } else {
                    edges.heartbeat(binding, m, cameraJson(m), receivedAt);
                    invalidateReportedTracking(binding,m,receivedAt);
                    edges.monitoringEvents().accepted(before, "HEARTBEAT", receivedAt);
                    outcome = "ACCEPTED"; reason = "HEARTBEAT_UPDATED";
                }
            } else if (m.trackingReport()) {
                TrackingResult tracking = tracking(binding, m, receivedAt);
                outcome = tracking.outcome; reason = tracking.reason; inboxId = tracking.inboxId;
                if ("INBOX_RECEIVED".equals(reason)
                        && edges.advanceReportWatermark(binding.opsDeviceId(), m.event(), m.timestamp()))
                    edges.monitoringEvents().accepted(before, "SENSING", receivedAt);
            } else if ("EndTracking".equals(m.event())) {
                endTracking(binding, m, receivedAt);
                edges.monitoringEvents().changed(before, receivedAt);
                outcome = "ACCEPTED"; reason = "TRACK_ENDED";
            } else if ("CameraStatus".equals(m.event())) {
                String camera = m.codeStatus() == 200 ? cameraJson(m) : null;
                if (m.codeStatus() != 200) {
                    completeCommand(commandId(binding.opsDeviceId(), "EO_CAMERA_STATUS"), m, receivedAt);
                    outcome = "ACCEPTED"; reason = "COMMAND_FAILED";
                } else if ("live".equals(binding.sourceMode()) && camera == null) {
                    // A command receipt is independent of a usable camera report.
                    completeCommand(commandId(binding.opsDeviceId(), "EO_CAMERA_STATUS"), m, receivedAt);
                    outcome = "REJECTED"; reason = "CAMERA_REPORT_MISSING";
                } else if (("live".equals(binding.sourceMode()) && m.timestamp() <= receivedAt - cameraMaxAge)
                        || !edges.advanceReportWatermark(binding.opsDeviceId(), m.event(), m.timestamp())) {
                    completeCommand(commandId(binding.opsDeviceId(), "EO_CAMERA_STATUS"), m, receivedAt);
                    outcome = "IGNORED"; reason = "STALE_CAMERA_STATUS";
                } else {
                    cameraStatus(binding, m, camera, receivedAt);
                    edges.monitoringEvents().accepted(before, "STATUS", receivedAt);
                    outcome = "ACCEPTED"; reason = "CAMERA_STATUS";
                }
            } else throw new EoEdgeEnvelope.Rejected("UNKNOWN_EVENT");
        } catch (EoEdgeEnvelope.Rejected ex) { reason = ex.getMessage(); }
        mqtt.diagnostic(broker, binding == null ? null : binding.opsDeviceId(), topic, EoEdgeEnvelope.hash(bytes),
                receivedAt, outcome, reason);
        if (binding != null) edges.counted(binding.opsDeviceId(), outcome);
    }

    private record StatusResult(String outcome, String reason) { }

    private StatusResult receiveStatus(com.uav.lowaltitude.modules.device.infrastructure.VideoStatusRepository.Binding b,
                                       EoEdgeEnvelope m, String topic, int packet, int qos, boolean retained,
                                       boolean duplicate, long receivedAt) {
        if (!b.subscribed()) throw new EoEdgeEnvelope.Rejected("SUBSCRIPTION_UNCONFIRMED");
        if (retained) throw new EoEdgeEnvelope.Rejected("RETAINED_NOT_REALTIME");
        if (qos != 1) throw new EoEdgeEnvelope.Rejected("QOS1_REQUIRED");
        boolean heartbeat = "HeartBeat".equals(m.event());
        if (!heartbeat && !"CameraStatus".equals(m.event()))
            throw new EoEdgeEnvelope.Rejected("PROTOCOL_EVENT_UNSUPPORTED");
        if (!Integer.valueOf(200).equals(m.codeStatus()))
            throw new EoEdgeEnvelope.Rejected(heartbeat ? "HEARTBEAT_FAILED" : "CAMERA_FAILED");
        if (m.timestamp() > receivedAt) throw new EoEdgeEnvelope.Rejected("REPORT_TIME_IN_FUTURE");
        if (m.timestamp() <= 0 || m.timestamp() < b.boundAt()
                || m.timestamp() <= receivedAt - (heartbeat ? heartbeatTimeout : cameraMaxAge))
            throw new EoEdgeEnvelope.Rejected("STALE_REPORT");
        String camera = passiveCamera(m);
        if (!heartbeat && camera == null) throw new EoEdgeEnvelope.Rejected("CAMERA_REPORT_MISSING");
        if (mqtt.transportDuplicate(b.brokerId(),packet,topic,m.hash(),duplicate))
            return new StatusResult("DUPLICATE","MQTT_REDELIVERY");
        if (!edges.videoStatus().record(b.deviceId(),m,camera,receivedAt))
            return new StatusResult("IGNORED",heartbeat ? "STALE_HEARTBEAT" : "STALE_CAMERA_STATUS");
        return new StatusResult("ACCEPTED",heartbeat ? "HEARTBEAT_UPDATED" : "CAMERA_STATUS");
    }

    // Never persist task IDs, untrusted timestamps or arbitrary vendor metadata in this channel.
    private String passiveCamera(EoEdgeEnvelope m) {
        try {
            var camera = json.readTree(m.json()).path("metadata").path("cameraStatus");
            if (!camera.isObject()) return null;
            var values = json.createObjectNode();
            for (String field : java.util.List.of("panOrientAngle","tiltOrientAngle","hfov","vfov")) {
                var number = camera.path(field);
                if (number.isNumber() && Double.isFinite(number.doubleValue())) values.put(field,number.doubleValue());
            }
            if (values.isEmpty()) return null;
            if ("TRUE_NORTH".equals(camera.path("angleReference").asText())) values.put("angleReference","TRUE_NORTH");
            if ("DEG".equals(camera.path("angleUnit").asText())) values.put("angleUnit","DEG");
            var calibrated = camera.path("calibrated");
            if (calibrated.isBoolean()) values.put("calibrated",calibrated.booleanValue());
            return values.put("platformObservedAt",m.timestamp()).toString();
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new EoEdgeEnvelope.Rejected("INVALID_ENVELOPE");
        }
    }

    private TrackingResult tracking(Binding binding, EoEdgeEnvelope m, long receivedAt) {
        var task = m.taskId() == null ? null : edges.task(m.taskId());
        if (task == null || !binding.opsDeviceId().equals(String.valueOf(task.get("ops_device_id"))))
            throw new EoEdgeEnvelope.Rejected("TRACK_NOT_OPEN");
        String status = String.valueOf(task.get("status"));
        if (!"OPEN".equals(status) && !"ENDING".equals(status)) throw new EoEdgeEnvelope.Rejected("TRACK_NOT_OPEN");
        if (task.get("created_at") instanceof Number created && (m.timestamp()<created.longValue() || m.timestamp()>receivedAt))
            throw new EoEdgeEnvelope.Rejected("TRACK_REPORT_TIME_INVALID");
        if (m.codeStatus() != null && m.codeStatus() != 200) {
            edges.trackingFailure(m.taskId(), m.timestamp(), receivedAt);
            completeBegin(binding, task, m, receivedAt, false, null);
            return new TrackingResult("ACCEPTED", "COMMAND_FAILED", null);
        }
        String coordinateError = m.observationCoordinateError();
        if (coordinateError != null) {
            // The device's successful command receipt remains a fact. The
            // untrusted position must not enter fusion or refresh sensing state.
            completeBegin(binding, task, m, receivedAt, true, null);
            return new TrackingResult("REJECTED", coordinateError, null);
        }
        String existing = edges.existingHash(binding.source(), m.sourceMsgId());
        if (existing != null) {
            String outcome = existing.equals(m.hash()) ? "DUPLICATE" : "CONFLICT";
            return new TrackingResult(outcome, existing.equals(m.hash()) ? "SAME_MESSAGE" : "KEY_PAYLOAD_CONFLICT", null);
        }
        String inboxId = edges.inbox(binding, m, receivedAt);
        if (inboxId == null) {
            String again = edges.existingHash(binding.source(), m.sourceMsgId());
            String outcome = again != null && again.equals(m.hash()) ? "DUPLICATE" : "CONFLICT";
            return new TrackingResult(outcome, outcome.equals("DUPLICATE") ? "SAME_MESSAGE" : "KEY_PAYLOAD_CONFLICT", null);
        }
        if (edges.advanceReportWatermark(binding.opsDeviceId(), "CameraStatus", m.timestamp()))
            edges.camera(binding, cameraJson(m), m.workState(), receivedAt);
        if (Integer.valueOf(1).equals(m.workState()) && actualTracking(m)) {
            edges.report(binding, receivedAt);
            if (m.timestamp()<=receivedAt) edges.trackingReport(m.taskId(),m.timestamp(),receivedAt);
        } else {
            edges.trackingFailure(m.taskId(),m.timestamp(),receivedAt);
        }
        completeBegin(binding, task, m, receivedAt, true, inboxId);
        return new TrackingResult("ACCEPTED", "INBOX_RECEIVED", inboxId);
    }

    private void completeBegin(Binding binding, java.util.Map<String, Object> task, EoEdgeEnvelope m, long now,
                               boolean success, String inboxId) {
        String commandId = text(task, "begin_command_id");
        if (commandId == null) return;
        var command = edges.command(commandId);
        if (command == null) return;
        String from = String.valueOf(command.get("status"));
        if (java.util.List.of("SUCCEEDED", "FAILED", "CANCELLED").contains(from)) return;
        if ("TIMED_OUT".equals(from) && command.get("issued_at")==null) return;
        if (command.get("issued_at") instanceof Number issued && m.timestamp()<issued.longValue()) return;
        String to = success ? "SUCCEEDED" : "FAILED";
        String code = m.codeStatus() == null ? null : String.valueOf(m.codeStatus());
        if (edges.updateCommand(commandId, from, to, now, code, m.json()) == 1) {
            if (inboxId != null) edges.addReceipt(commandId, inboxId, code, now, m.json());
            else edges.addControlReceipt(commandId, code, m.timestamp(), now, m.json());
        }
        if (!success) edges.updateTask(m.taskId(), String.valueOf(task.get("status")), "FAILED", null, now);
    }

    private void endTracking(Binding binding, EoEdgeEnvelope m, long receivedAt) {
        var task = edges.task(m.taskId());
        if (task == null || !binding.opsDeviceId().equals(text(task, "ops_device_id")))
            throw new EoEdgeEnvelope.Rejected("TRACK_NOT_OPEN");
        String from = text(task, "status");
        if (task.get("created_at") instanceof Number created && (m.timestamp()<created.longValue() || m.timestamp()>receivedAt))
            throw new EoEdgeEnvelope.Rejected("TRACK_REPORT_TIME_INVALID");
        var endCommand = edges.command(text(task,"end_command_id"));
        if (endCommand!=null && endCommand.get("issued_at") instanceof Number issued && m.timestamp()<issued.longValue())
            throw new EoEdgeEnvelope.Rejected("TRACK_REPORT_TIME_INVALID");
        boolean firstCompletion = false;
        if (("OPEN".equals(from) || "ENDING".equals(from)) && Integer.valueOf(200).equals(m.codeStatus()))
            firstCompletion = edges.updateTask(m.taskId(), from, "ENDED",
                    text(task, "end_command_id"), receivedAt) == 1;
        String commandId = text(task, "end_command_id");
        completeCommand(commandId, m, receivedAt);
        if (firstCompletion && Integer.valueOf(200).equals(m.codeStatus())
                && edges.advanceReportWatermark(binding.opsDeviceId(), m.event(), m.timestamp()))
            edges.camera(binding, cameraJson(m), m.workState() == null ? 0 : m.workState(), receivedAt);
    }

    private void cameraStatus(Binding binding, EoEdgeEnvelope m, String camera, long receivedAt) {
        completeCommand(commandId(binding.opsDeviceId(), "EO_CAMERA_STATUS"), m, receivedAt);
        edges.camera(binding, camera, m.workState(), receivedAt);
        invalidateReportedTracking(binding,m,receivedAt);
    }
    private void invalidateReportedTracking(Binding binding,EoEdgeEnvelope m,long receivedAt) {
        if(m.taskId()==null || !java.util.Set.of("TURNING","LOST","UNKNOWN","STOPPED").contains(cameraState(m)))return;
        var task=edges.task(m.taskId());
        if(task!=null && binding.opsDeviceId().equals(text(task,"ops_device_id"))
                && java.util.Set.of("OPEN","ENDING").contains(text(task,"status"))
                && task.get("created_at") instanceof Number created && m.timestamp()>=created.longValue())
            edges.trackingFailure(m.taskId(),m.timestamp(),receivedAt);
    }

    private void completeCommand(String commandId, EoEdgeEnvelope m, long now) {
        if (commandId == null) return;
        var command = edges.command(commandId);
        if (command == null) return;
        String from = String.valueOf(command.get("status"));
        if (java.util.List.of("SUCCEEDED", "FAILED", "CANCELLED").contains(from)) return;
        if ("TIMED_OUT".equals(from) && command.get("issued_at")==null) return;
        if (command.get("issued_at") instanceof Number issued && m.timestamp()<issued.longValue()) return;
        boolean success = m.codeStatus() != null && m.codeStatus() == 200;
        String code = m.codeStatus() == null ? null : String.valueOf(m.codeStatus());
        if (edges.updateCommand(commandId, from, success ? "SUCCEEDED" : "FAILED", now, code, m.json()) == 1)
            edges.addControlReceipt(commandId, code, m.timestamp(), now, m.json());
    }

    private String commandId(String deviceId, String type) {
        var command = edges.commandByType(deviceId, type);
        return command == null ? null : String.valueOf(command.get("command_id"));
    }
    private String cameraJson(EoEdgeEnvelope m) {
        try {
            JsonNode metadata = json.readTree(m.json()).path("metadata");
            JsonNode camera = metadata.path("cameraStatus");
            if (!camera.isObject() || ("CameraStatus".equals(m.event()) && camera.isEmpty())) return null;
            var stamped=((com.fasterxml.jackson.databind.node.ObjectNode)camera).deepCopy();
            stamped.put("platformObservedAt",m.timestamp());
            stamped.put("platformTaskId",m.taskId());
            stamped.put("platformEvent",m.event());
            return stamped.toString();
        } catch (Exception ex) { return null; }
    }
    private String cameraState(EoEdgeEnvelope m) {
        try {return json.readTree(m.json()).path("metadata").path("cameraStatus").path("trackingState").asText("");}
        catch(Exception ex) {return "";}
    }
    private boolean actualTracking(EoEdgeEnvelope m) {
        String state=cameraState(m);
        // Existing real devices without the extension retain the protocol's workState contract.
        return state.isEmpty() || "TRACKING".equals(state);
    }
    private static String text(java.util.Map<String, Object> row, String key) {
        Object value = row.get(key); return value == null ? null : String.valueOf(value);
    }
    private record TrackingResult(String outcome, String reason, String inboxId) { }
}
