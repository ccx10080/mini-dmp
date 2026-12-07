-- =============================================================================
-- mini-dmp 本地 DuckDB 示例数仓初始化脚本（ODS / DIM / DWD / DWS 分层示例）
-- =============================================================================

CREATE SCHEMA IF NOT EXISTS ods;
CREATE SCHEMA IF NOT EXISTS dim;
CREATE SCHEMA IF NOT EXISTS dwd;
CREATE SCHEMA IF NOT EXISTS dws;

-- 1. 公共维度表：门店组织维表
CREATE TABLE IF NOT EXISTS dim.dim_store (
    store_id    VARCHAR PRIMARY KEY,
    store_name  VARCHAR,
    city_name   VARCHAR,
    region_name VARCHAR
);

DELETE FROM dim.dim_store;
INSERT INTO dim.dim_store VALUES
    ('S001', '上海静安店', '上海', '华东区'),
    ('S002', '杭州西湖店', '杭州', '华东区'),
    ('S003', '北京朝阳店', '北京', '华北区'),
    ('S004', '深圳南山店', '深圳', '华南区');

-- 2. 明细事实表：交易订单明细（DWD）
CREATE TABLE IF NOT EXISTS dwd.dwd_trade_order_detail (
    order_id     VARCHAR PRIMARY KEY,
    store_id     VARCHAR,
    user_id      VARCHAR,
    channel_code VARCHAR,
    order_status VARCHAR,
    pay_amt      DOUBLE,
    pay_date     DATE
);

DELETE FROM dwd.dwd_trade_order_detail;
INSERT INTO dwd.dwd_trade_order_detail VALUES
    ('ORD-1001', 'S001', 'U01', 'IOS',     'PAID', 520.00, DATE '2026-11-01'),
    ('ORD-1002', 'S001', 'U02', 'ANDROID', 'PAID', 380.50, DATE '2026-11-01'),
    ('ORD-1003', 'S002', 'U03', 'WEB',     'PAID', 910.00, DATE '2026-11-01'),
    ('ORD-1004', 'S003', 'U04', 'IOS',     'PAID', 640.00, DATE '2026-11-02'),
    ('ORD-1005', 'S004', 'U05', 'ANDROID', 'PAID', 430.00, DATE '2026-11-02'),
    ('ORD-1006', 'S002', 'U06', 'IOS',     'PAID', 760.00, DATE '2026-11-03');

-- 3. 汇总宽表：交易日汇总表（DWS，由调度任务定期刷新）
CREATE OR REPLACE TABLE dws.dws_trade_order_1d AS
SELECT
    t.pay_date,
    s.region_name,
    t.channel_code AS channel,
    SUM(t.pay_amt) AS pay_amount,
    COUNT(DISTINCT t.order_id) AS paid_order_cnt
FROM dwd.dwd_trade_order_detail t
LEFT JOIN dim.dim_store s ON t.store_id = s.store_id
WHERE t.order_status IN ('PAID', 'COMPLETED')
GROUP BY t.pay_date, s.region_name, t.channel_code;
