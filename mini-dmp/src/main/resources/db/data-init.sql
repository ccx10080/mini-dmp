-- =============================================================================
-- mini-dmp 初始化种子数据（幂等 MERGE，支持重复启动）
-- =============================================================================

MERGE INTO dmp_datasource (id, code, name, engine_type, connection_cfg, env, status, owner)
KEY (code) VALUES
(1, 'ds_local_duckdb', '本地内置 DuckDB 数仓', 'duckdb', '{"jdbcUrl":"jdbc:duckdb:./data/dmp_dw.duckdb"}', 'prod', 'active', 'system');

MERGE INTO dmp_business_domain (id, domain_code, domain_name, description, owner)
KEY (domain_code) VALUES
(1, 'trade', '交易域', '订单、支付与退款核心交易主题域', 'data_team');

MERGE INTO dmp_table_asset (id, datasource_id, db_name, schema_name, table_name, layer, domain_code, cn_name, description, partition_key, tech_owner, biz_owner)
KEY (datasource_id, db_name, schema_name, table_name) VALUES
(1, 1, 'dmp_dw', 'dwd', 'dwd_trade_order_detail', 'DWD', 'trade', '交易订单明细事实表', '清洗后的订单商品粒度明细', 'pay_date', 'data_team', 'biz_ops'),
(2, 1, 'dmp_dw', 'dim', 'dim_store', 'DIM', 'trade', '门店组织维度表', '大区-省份-城市-门店层级维表', NULL, 'data_team', 'biz_ops'),
(3, 1, 'dmp_dw', 'dws', 'dws_trade_order_1d', 'DWS', 'trade', '交易日汇总宽表', '按日-大区-渠道轻度汇总', 'pay_date', 'data_team', 'biz_ops');

MERGE INTO dmp_semantic_model (id, model_code, model_name, domain_code, primary_table_id, time_column, joins_cfg, pre_aggs_cfg, yaml_content, status, owner)
KEY (model_code) VALUES
(1, 'sm_trade_order', '交易订单语义模型', 'trade', 1, 'pay_date',
 '[{"name":"d_store","table":"dim.dim_store","type":"LEFT","on":"t.store_id = d_store.store_id"}]',
 '[{"name":"dws_trade_order_1d","targetTable":"dws.dws_trade_order_1d","dimensions":["pay_date","region_name","channel"],"metrics":["pay_amount","paid_order_cnt"]}]',
 'classpath:semantic/models/sm_trade_order.yaml', 'published', 'data_team');

MERGE INTO dmp_dimension (id, dim_code, dim_name, model_code, sql_expr, data_type, hierarchy_cfg, is_time_dim, granularities, description)
KEY (dim_code) VALUES
(1, 'pay_date', '支付日期', 'sm_trade_order', 't.pay_date', 'DATE', '[]', TRUE, '["day","week","month"]', '订单支付日期'),
(2, 'region_name', '大区', 'sm_trade_order', 'd_store.region_name', 'STRING', '["region_name","city_name","store_name"]', FALSE, '[]', '销售大区'),
(3, 'channel', '下单渠道', 'sm_trade_order', 't.channel_code', 'STRING', '[]', FALSE, '[]', 'IOS / ANDROID / WEB');

MERGE INTO dmp_metric_definition (id, metric_code, metric_name, metric_type, domain_code, model_code, agg_type, formula_expr, unit, format_pattern, biz_caliber, tech_owner, biz_owner, status)
KEY (metric_code) VALUES
(1, 'pay_amount', '支付金额', 'ATOMIC', 'trade', 'sm_trade_order', 'SUM', 'SUM(t.pay_amt)', '元', '#,##0.00', '已支付订单的实付金额总和', 'data_team', 'biz_ops', 'published'),
(2, 'paid_order_cnt', '支付订单数', 'ATOMIC', 'trade', 'sm_trade_order', 'COUNT', 'COUNT(DISTINCT t.order_id)', '笔', '#,##0', '已完成支付的去重订单数', 'data_team', 'biz_ops', 'published'),
(3, 'aov', '客单价', 'COMPOSITE', 'trade', 'sm_trade_order', 'EXPR', 'CASE WHEN COUNT(DISTINCT t.order_id) = 0 THEN 0 ELSE SUM(t.pay_amt) / COUNT(DISTINCT t.order_id) END', '元', '#,##0.00', '支付金额 / 支付订单数', 'data_team', 'biz_ops', 'published');

MERGE INTO dmp_dqc_rule (id, rule_code, table_id, column_name, rule_type, check_expr, severity, owner)
KEY (rule_code) VALUES
(1, 'dqc_dwd_order_not_null', 1, 'order_id', 'NOT_NULL', 'SELECT COUNT(*) FROM dwd.dwd_trade_order_detail WHERE order_id IS NULL', 'BLOCK', 'data_team'),
(2, 'dqc_dwd_pay_amt_positive', 1, 'pay_amt', 'CUSTOM_SQL', 'SELECT COUNT(*) FROM dwd.dwd_trade_order_detail WHERE pay_amt < 0', 'BLOCK', 'data_team');

MERGE INTO dmp_api_client (id, client_id, client_name, client_type, api_key_hash, allowed_models, qps_limit, status)
KEY (client_id) VALUES
(1, 'mini-bi-web', 'Mini BI 自助分析平台', 'SELF_BI', 'dev-local-key', '["*"]', 100, 'active');

MERGE INTO dmp_column_asset (table_id, column_name, data_type, is_primary_key, is_nullable, security_level, cn_name, ordinal_pos)
KEY (table_id, column_name) VALUES
(2, 'region_name', 'VARCHAR', FALSE, TRUE, 'L3', '销售大区', 4);

MERGE INTO dmp_row_level_policy (policy_name, model_code, role_code, filter_expr, priority, enabled)
KEY (policy_name) VALUES
('rls_regional_manager', 'sm_trade_order', 'regional_manager', 'd_store.region_name = ''{{user.region}}''', 10, TRUE);

MERGE INTO dmp_security_policy (policy_name, target_level, column_id, role_code, mask_strategy, enabled)
KEY (policy_name) VALUES
('cls_guest_mask_l3', 'L3', NULL, 'guest', 'MASK_ALL', TRUE);
