-- PulseTrace APM — Least-Privilege Oracle Monitoring Account
-- Run as DBA/PDBADMIN inside the target PDB (e.g., FREEPDB1). Never use SYSDBA for routine monitoring.

CREATE USER pulsetrace_dbm IDENTIFIED BY "CHANGE_ME_STRONG_ORACLE_PASSWORD";
GRANT CREATE SESSION TO pulsetrace_dbm;

-- 1. Basic monitoring privileges (instance, sessions, resource limits, system stats)
GRANT SELECT ON SYS.V_$INSTANCE TO pulsetrace_dbm;
GRANT SELECT ON SYS.V_$DATABASE TO pulsetrace_dbm;
GRANT SELECT ON SYS.V_$SESSION TO pulsetrace_dbm;
GRANT SELECT ON SYS.V_$RESOURCE_LIMIT TO pulsetrace_dbm;
GRANT SELECT ON SYS.V_$SYSSTAT TO pulsetrace_dbm;

-- 2. Extended SQL statistics & tablespace storage privileges
GRANT SELECT ON SYS.V_$SQLSTATS TO pulsetrace_dbm;
GRANT SELECT ON SYS.DBA_TABLESPACES TO pulsetrace_dbm;
GRANT SELECT ON SYS.DBA_DATA_FILES TO pulsetrace_dbm;
GRANT SELECT ON SYS.DBA_FREE_SPACE TO pulsetrace_dbm;

-- 3. Optional advanced investigation (only if lock/wait diagnostics are required)
-- GRANT SELECT ON SYS.V_$LOCK TO pulsetrace_dbm;
-- GRANT SELECT ON SYS.V_$SESSION_WAIT TO pulsetrace_dbm;
