-- 首次初始化 PostgreSQL 容器时自动创建独立自动化测试库，避免与开发库数据及加密主密钥冲突
SELECT 'CREATE DATABASE multiclouddrive_test'
WHERE NOT EXISTS (
    SELECT 1 FROM pg_database WHERE datname = 'multiclouddrive_test'
)\gexec
