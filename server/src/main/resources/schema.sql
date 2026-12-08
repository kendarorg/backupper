CREATE TABLE IF NOT EXISTS users (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  username VARCHAR(100) NOT NULL,
  password_hash VARCHAR(100) NOT NULL,
  role VARCHAR(10) NOT NULL,
  must_change BOOLEAN NOT NULL DEFAULT FALSE,
  created_ms BIGINT NOT NULL,
  CONSTRAINT uk_users_name UNIQUE (username)
);
CREATE TABLE IF NOT EXISTS devices (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT NOT NULL,
  device_id VARCHAR(100) NOT NULL,
  first_seen_ms BIGINT NOT NULL,
  last_seen_ms BIGINT NOT NULL,
  CONSTRAINT uk_devices UNIQUE (user_id, device_id)
);
CREATE TABLE IF NOT EXISTS targets (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT NOT NULL,
  name VARCHAR(100) NOT NULL,
  path VARCHAR(500) NOT NULL,
  description VARCHAR(500) NOT NULL DEFAULT '',
  type_hint VARCHAR(20) NULL,
  indexed BOOLEAN NOT NULL DEFAULT FALSE,
  indexed_ms BIGINT NOT NULL DEFAULT 0,
  bound_device VARCHAR(100) NULL,
  CONSTRAINT uk_targets_name UNIQUE (user_id, name),
  CONSTRAINT uk_targets_path UNIQUE (path)
);
CREATE TABLE IF NOT EXISTS files (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  target_id BIGINT NOT NULL,
  path VARCHAR(2048) NOT NULL,
  path_hash CHAR(40) NOT NULL,
  source_path VARCHAR(2048) NULL,
  source_hash CHAR(40) NULL,
  size BIGINT NOT NULL,
  created_ms BIGINT NOT NULL,
  modified_ms BIGINT NOT NULL,
  ref_ms BIGINT NOT NULL,
  device VARCHAR(100) NULL,
  CONSTRAINT uk_files_path UNIQUE (target_id, path_hash),
  KEY idx_files_source (target_id, source_hash)
);
CREATE TABLE IF NOT EXISTS conflicts (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  target_id BIGINT NOT NULL,
  existing_path VARCHAR(2048) NOT NULL,
  source_path VARCHAR(2048) NULL,
  stored_name VARCHAR(200) NOT NULL,
  size BIGINT NOT NULL,
  created_ms BIGINT NOT NULL,
  modified_ms BIGINT NOT NULL,
  ref_ms BIGINT NOT NULL,
  reason VARCHAR(200) NOT NULL,
  device VARCHAR(100) NOT NULL,
  detected_ms BIGINT NOT NULL,
  KEY idx_conflicts_target (target_id)
);
CREATE TABLE IF NOT EXISTS runs (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  username VARCHAR(100) NOT NULL,
  device VARCHAR(100) NOT NULL,
  target_name VARCHAR(100) NOT NULL,
  target_id BIGINT NOT NULL,
  run_mode VARCHAR(10) NOT NULL,
  backup_type VARCHAR(20) NOT NULL,
  outcome VARCHAR(10) NOT NULL,
  start_ms BIGINT NOT NULL,
  end_ms BIGINT NOT NULL,
  uploaded INT NOT NULL,
  overwritten INT NOT NULL,
  conflicts INT NOT NULL,
  skipped INT NOT NULL,
  deleted INT NOT NULL,
  failed INT NOT NULL,
  bytes BIGINT NOT NULL,
  msg VARCHAR(1000) NULL,
  KEY idx_runs_user (username, start_ms),
  KEY idx_runs_start (start_ms)
);
CREATE TABLE IF NOT EXISTS logs (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  ts_ms BIGINT NOT NULL,
  log_level VARCHAR(10) NOT NULL,
  username VARCHAR(100) NULL,
  device VARCHAR(100) NULL,
  target_name VARCHAR(100) NULL,
  msg VARCHAR(2000) NOT NULL,
  KEY idx_logs_ts (ts_ms)
);
CREATE TABLE IF NOT EXISTS settings (
  k VARCHAR(100) PRIMARY KEY,
  v VARCHAR(4000) NOT NULL
);

CREATE TABLE IF NOT EXISTS target_dry (
  target_id BIGINT PRIMARY KEY,
  mode VARCHAR(10) NOT NULL
);
CREATE TABLE IF NOT EXISTS run_dry (
  run_id BIGINT PRIMARY KEY,
  total_entries INT NOT NULL,
  stored_entries INT NOT NULL
);
CREATE TABLE IF NOT EXISTS run_plan (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  run_id BIGINT NOT NULL,
  action VARCHAR(12) NOT NULL,
  path VARCHAR(2048) NOT NULL,
  dest VARCHAR(2048) NULL,
  size BIGINT NOT NULL,
  detail VARCHAR(300) NULL,
  KEY idx_run_plan_run (run_id)
);
