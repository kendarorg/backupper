package kbackup.server;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "kbackup")
public class KBackupProperties {
    private int tcpPort = 8765;
    private String storageRoot = "/storage";
    private String backupSelfDir = "/backup-self";
    private String settingsDir = "/config";
    private String downloadsDir = "/downloads";
    private String logDir = "./logs";
    private String adminPassword = "";
    private String mysqldumpCommand = "mysqldump";
    private long loginFailDelayMs = 1000;

    public int getTcpPort() { return tcpPort; }
    public void setTcpPort(int v) { tcpPort = v; }
    public String getStorageRoot() { return storageRoot; }
    public void setStorageRoot(String v) { storageRoot = v; }
    public String getBackupSelfDir() { return backupSelfDir; }
    public void setBackupSelfDir(String v) { backupSelfDir = v; }
    public String getSettingsDir() { return settingsDir; }
    public void setSettingsDir(String v) { settingsDir = v; }
    public String getDownloadsDir() { return downloadsDir; }
    public void setDownloadsDir(String v) { downloadsDir = v; }
    public String getLogDir() { return logDir; }
    public void setLogDir(String v) { logDir = v; }
    public String getAdminPassword() { return adminPassword; }
    public void setAdminPassword(String v) { adminPassword = v; }
    public String getMysqldumpCommand() { return mysqldumpCommand; }
    public void setMysqldumpCommand(String v) { mysqldumpCommand = v; }
    public long getLoginFailDelayMs() { return loginFailDelayMs; }
    public void setLoginFailDelayMs(long v) { loginFailDelayMs = v; }
}
