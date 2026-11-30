package kbackup.desktop;

import kbackup.common.client.LogLevel;

import java.nio.file.Path;

/** Headless desktop service: scheduler + local web UI on 127.0.0.1 (default port 8766, -Dkbackup.port / KBACKUP_PORT). */
public final class Main {
    public static void main(String[] args) throws Exception {
        Path data = Platform.dataDir();
        LocalLog log = new LocalLog(data.resolve("logs"));
        AppConfig config = AppConfig.load(data.resolve("config.json"));
        Trash trash = new Trash(data.resolve("trash"));
        RunManager runs = new RunManager(config, log, trash);
        WebServer web = new WebServer(config, runs, log);
        int port = Integer.parseInt(System.getProperty("kbackup.port", System.getenv("KBACKUP_PORT") != null ? System.getenv("KBACKUP_PORT") : "8766"));
        int bound = web.start(port);
        Scheduler sched = new Scheduler(config, runs, log, trash);
        sched.start(15_000, 30_000);
        log.log(LogLevel.INFO, null, "KBackup desktop started; UI at http://127.0.0.1:" + bound + "/ (data dir " + data + ")");
        System.out.println("KBackup desktop UI: http://127.0.0.1:" + bound + "/");
        Runtime.getRuntime().addShutdownHook(new Thread(() -> log.log(LogLevel.INFO, null, "KBackup desktop stopping")));
        Thread.currentThread().join();
    }
}
