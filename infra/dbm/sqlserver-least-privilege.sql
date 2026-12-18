-- PulseTrace APM — Least-Privilege Microsoft SQL Server Monitoring Account
-- Never grant sysadmin for routine monitoring.

USE master;
GO
CREATE LOGIN pulsetrace_dbm WITH PASSWORD = 'CHANGE_ME_StrongSqlServerPass!23';
GO

-- Basic + DMV monitoring permissions (SQL Server 2019+)
GRANT VIEW SERVER STATE TO pulsetrace_dbm;
GRANT VIEW ANY DATABASE TO pulsetrace_dbm;
GRANT VIEW ANY DEFINITION TO pulsetrace_dbm;

-- SQL Server 2022+ granular alternative (replace VIEW SERVER STATE if preferred):
-- GRANT VIEW SERVER PERFORMANCE STATE TO pulsetrace_dbm;
GO
