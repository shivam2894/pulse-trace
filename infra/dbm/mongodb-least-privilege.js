// PulseTrace APM — Least-Privilege MongoDB Monitoring Account
// Run against the admin database. Never use root role for routine monitoring.

db.getSiblingDB("admin").createUser({
  user: "pulsetrace_dbm",
  pwd: "CHANGE_ME_StrongMongoPass!23",
  roles: [
    { role: "clusterMonitor", db: "admin" },
    { role: "readAnyDatabase", db: "admin" }
  ]
});
