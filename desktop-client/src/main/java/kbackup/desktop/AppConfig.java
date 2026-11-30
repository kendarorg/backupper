package kbackup.desktop;

import kbackup.common.client.ClientConfig;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;

/** Persisted configuration (config.json in the data dir). Thread-safe via synchronized methods. */
public final class AppConfig {
    private final Path file;
    public String serverHost = "localhost";
    public int serverPort = kbackup.common.protocol.Protocol.DEFAULT_PORT;
    public String user = "";
    public String password = "";
    public String deviceId = Platform.hostName() + "-" + Integer.toHexString(new Random().nextInt(0xfff) + 0x1000);
    public int parallelism = 4;
    public final List<JobConfig> jobs = new ArrayList<>();

    public AppConfig(Path file) { this.file = file; }

    @SuppressWarnings("unchecked")
    public static AppConfig load(Path file) throws IOException {
        AppConfig c = new AppConfig(file);
        if (Files.exists(file)) {
            Map<String, Object> m = Json.parseObject(Files.readString(file, StandardCharsets.UTF_8));
            c.serverHost = Json.str(m, "serverHost", c.serverHost);
            c.serverPort = (int) Json.lng(m, "serverPort", c.serverPort);
            c.user = Json.str(m, "user", "");
            c.password = Json.str(m, "password", "");
            c.deviceId = Json.str(m, "deviceId", c.deviceId);
            c.parallelism = (int) Json.lng(m, "parallelism", 4);
            if (m.get("jobs") instanceof List<?> l)
                for (Object o : l) c.jobs.add(JobConfig.fromMap((Map<String, Object>) o, null));
        } else c.save();
        return c;
    }

    public synchronized void save() throws IOException {
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, Json.write(toMap(true)), StandardCharsets.UTF_8);
        try { Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------")); } catch (Exception ignored) { }
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
    }

    public synchronized Map<String, Object> toMap(boolean withPassword) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("serverHost", serverHost);
        m.put("serverPort", serverPort);
        m.put("user", user);
        if (withPassword) m.put("password", password); else m.put("passwordSet", !password.isEmpty());
        m.put("deviceId", deviceId);
        m.put("parallelism", parallelism);
        List<Object> js = new ArrayList<>();
        for (JobConfig j : jobs) js.add(j.toMap());
        m.put("jobs", js);
        return m;
    }

    public synchronized ClientConfig client() {
        return new ClientConfig().server(serverHost, serverPort).credentials(user, password, deviceId)
                .parallelism(parallelism);
    }

    public synchronized JobConfig job(String id) {
        for (JobConfig j : jobs) if (j.id.equals(id)) return j;
        return null;
    }
}
