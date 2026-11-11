# 地图与区县配置实施计划

用户已批准实施，2026-11-04 追加后台配置区县窗口。工作在隔离目录，保留现有权限隔离改动，完成后仅回写本任务文件。不提交、不部署服务器。

1. 区划资料：取得济南、东营真实 WGS84 边界，核对行政代码、数量、来源与版本；不得把裁剪矩形、GCJ02 或模型推测当行政边界。
2. 后端：每个地图包独立保存不可变区划配置版本，平台地图上传权限可预览/保存；校验城市、代码、几何、来源、校验和、并发与幂等，追加审计。保存当前包刷新运行修订号，保存未启用包不切图。前台只读同版上下文，缺资料明确 MISSING。空域地图范围查询沿原权限在服务端按可靠几何过滤，统计和分页同条件；全部授权查询保留。
3. 后台：地图版本行增加配置区县窗口，选择 GeoJSON、填写来源/版本、预览覆盖关系、保存；列表显示配置状态及数量，保存结果回读。
4. 前台：空域管理显示地图城市/覆盖，地图范围与全部授权切换，未配置禁用并显示“当前地图未配置区县资料”；跨城清空旧区县/详情，异步结果绑定版本，区县选择定位一次，自动刷新保留手动视野。跨业务城市显示未接入，不显示假的零。
5. 验证：后端针对性 H2/PostgreSQL 测试及 package、两前端 build/扫描、审查本次差异；实际通过浏览器配置资料、启用济南、选择区县、回滚东营并核对结果。无验收种子、无业务数据造假、无权限扩张。

接口约定：管理 GET /map-packages/{id}/regions；POST /map-packages/{id}/regions/preview；PUT /map-packages/{id}/regions。JSON 请求含 geojson、source、source_url、data_version，保存另含 expected_version（区划版本，未配置为0）、expected_package_version、preview_sha256。响应含 package_id、config_version、state、source、source_url、data_version、sha256、district_count、covered_count、coverage_kind、districts（district_code、name、city_code、coverage、bounds、visible_bounds）。前台 GET /airspaces/map-context?package_id=&revision= 返回相同配置摘要加 runtime/city/bounds/business_available，区县仅返回覆盖项。空域原 GET /airspaces 增加 map_package_id、map_revision、map_district_code 可选参数，不带时保持原授权台账；带时计数与数据同源空间过滤，不修改业务归属。

说明：坐标区县筛选表示行政边界内/相交的空间范围；全部授权台账的所属区县仍用原 district_id，不靠同名合并。当前底图属于其他业务城市时不发业务空间查询，接口亦明确返回不可用，地图浏览和区县定位仍可用。
