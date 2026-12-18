package com.learn.secureagents;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;

import com.nimbusds.jose.jwk.RSAKey;

import org.springframework.context.ConfigurableApplicationContext;

import com.learn.secureagents.authserver.AuthServer;
import com.learn.secureagents.mcpserver.ClaimsMcpServer;
import com.learn.secureagents.payoutagent.PayoutAgent;
import com.learn.secureagents.reportingbot.ReportingBot;

/**
 * Starts the three servers in THIS JVM, each a separate Spring Boot application on its own
 * localhost port, talking real HTTP to each other. No Docker, no extra processes.
 * <pre>
 *   auth server   http://localhost:A    issues tokens
 *   MCP server    http://localhost:M    claims tools at /mcp        (resource "http://localhost:M")
 *   payout agent  http://localhost:P    A2A agent                   (resource "http://localhost:P")
 * </pre>
 * Ports are chosen up front because each server must know the others' URLs: the auth server
 * keeps the allow-list of resources, the resource servers trust the auth server's issuer.
 */
public record Platform(ConfigurableApplicationContext authServer, ConfigurableApplicationContext mcpServer,
        ConfigurableApplicationContext payoutAgent, String issuer, String mcpUrl, String payoutUrl, RSAKey botKey)
        implements AutoCloseable {

    public static Platform start() {
        int[] ports = freePorts(3);
        String issuer = "http://localhost:" + ports[0];
        String mcpUrl = "http://localhost:" + ports[1];
        String payoutUrl = "http://localhost:" + ports[2];
        // The reporting bot makes its own key pair and registers only the public half with the AS.
        // (Here both live in this JVM; in production the private key never leaves the bot.)
        RSAKey botKey = ReportingBot.newKey();
        ConfigurableApplicationContext as = AuthServer.start(ports[0], mcpUrl, payoutUrl,
                botKey.toPublicJWK().toJSONString());
        ConfigurableApplicationContext mcp = ClaimsMcpServer.start(ports[1], issuer);
        ConfigurableApplicationContext payout = PayoutAgent.start(ports[2], issuer);
        return new Platform(as, mcp, payout, issuer, mcpUrl, payoutUrl, botKey);
    }

    @Override
    public void close() {
        payoutAgent.close();
        mcpServer.close();
        authServer.close();
    }

    private static int[] freePorts(int count) {
        ServerSocket[] sockets = new ServerSocket[count];
        int[] ports = new int[count];
        try {
            for (int i = 0; i < count; i++) { // hold all open so the OS hands out distinct ports
                sockets[i] = new ServerSocket(0);
                ports[i] = sockets[i].getLocalPort();
            }
            for (ServerSocket socket : sockets) {
                socket.close();
            }
            return ports;
        }
        catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Run the three servers until Enter is pressed, to poke at them with curl or a browser. */
    public static void main(String[] args) throws IOException {
        try (Platform platform = start()) {
            System.out.println("auth server  " + platform.issuer() + "/.well-known/oauth-authorization-server");
            System.out.println("MCP server   " + platform.mcpUrl() + "/.well-known/oauth-protected-resource");
            System.out.println("payout agent " + platform.payoutUrl() + PayoutAgent.CARD_PATH);
            System.out.println("Press Enter to stop.");
            System.in.read();
        }
    }
}
