package kbackup.common.client;

import kbackup.common.model.SessionSettings;
import kbackup.common.protocol.MessageChannel;
import kbackup.common.protocol.Messages.*;
import kbackup.common.protocol.Protocol;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;

import static org.junit.jupiter.api.Assertions.*;

class HeartbeatTest {
    /** A server that logs the client in and then goes silent (no Pong): the client must give up on its own. */
    @Test void silentServerIsDetected() throws Exception {
        try (ServerSocket ss = new ServerSocket(0)) {
            Thread t = new Thread(() -> {
                try (Socket s = ss.accept(); MessageChannel ch = MessageChannel.of(s)) {
                    ch.expect(Hello.class);
                    ch.send(new Hello(Protocol.VERSION, "silent"));
                    ch.expect(Login.class);
                    ch.send(new LoginResult(true, null));
                    ch.send(new Settings(SessionSettings.defaults()));
                    while (true) ch.receive(); // read, never answer
                } catch (IOException ignored) { }
            });
            t.setDaemon(true);
            t.start();
            ClientConfig cfg = new ClientConfig().server("localhost", ss.getLocalPort()).credentials("u", "p", "d");
            cfg.pingIntervalMs = 50;
            cfg.serverDeadMs = 400;
            long start = System.currentTimeMillis();
            try (ControlConnection c = ControlConnection.open(cfg)) {
                IOException e = assertThrows(IOException.class, () -> c.expect(TargetList.class));
                assertTrue(e.getMessage().contains("silent"), e.getMessage());
            }
            assertTrue(System.currentTimeMillis() - start < 5000);
        }
    }

    /** A server that answers every Ping keeps the connection alive past the dead-server limit. */
    @Test void pongKeepsConnectionAlive() throws Exception {
        try (ServerSocket ss = new ServerSocket(0)) {
            Thread t = new Thread(() -> {
                try (Socket s = ss.accept(); MessageChannel ch = MessageChannel.of(s)) {
                    ch.expect(Hello.class);
                    ch.send(new Hello(Protocol.VERSION, "alive"));
                    ch.expect(Login.class);
                    ch.send(new LoginResult(true, null));
                    ch.send(new Settings(SessionSettings.defaults()));
                    while (true) { var m = ch.receive(); if (m instanceof Ping) ch.send(new Pong()); }
                } catch (IOException ignored) { }
            });
            t.setDaemon(true);
            t.start();
            ClientConfig cfg = new ClientConfig().server("localhost", ss.getLocalPort()).credentials("u", "p", "d");
            cfg.pingIntervalMs = 50;
            cfg.serverDeadMs = 400;
            try (ControlConnection c = ControlConnection.open(cfg)) {
                Thread.sleep(1200);
                c.send(new ListTargets()); // still usable
            }
        }
    }
}
