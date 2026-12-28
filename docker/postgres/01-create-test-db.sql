-- 首次初始化 PostgreSQL 容器时自动创建独立自动化测试库，避免与开发库数据及加密主密钥冲突
\set test_db multiclouddrive_test
\getenv test_db TEST_DB_NAME
SELECT format('CREATE DATABASE %I', db_name)
FROM (
    SELECT COALESCE(NULLIF(btrim(:'test_db'), ''), 'multiclouddrive_test') AS db_name
) AS target
WHERE NOT EXISTS (
    SELECT 1 FROM pg_database WHERE datname = target.db_name
)\gexec
