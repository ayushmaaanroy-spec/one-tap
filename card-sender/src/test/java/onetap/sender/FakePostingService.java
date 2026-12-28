package onetap.sender;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

/** Stands in for the posting service. It remembers each message and answers the way a test tells it to. */
class FakePostingService {

    /** Read the message but never answer, like a reply that gets lost on the way back. */
    static final int NO_REPLY = 0;

    final List<String> messages = new CopyOnWriteArrayList<>();
    final List<Long> arrivedAtNanos = new CopyOnWriteArrayList<>();
    private final Queue<Integer> answers = new ArrayDeque<>();
    private final Map<String, String> pages = new ConcurrentHashMap<>();
    private final HttpServer server;

    FakePostingService() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::answer);
        server.start();
    }

    String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    /** One status per message, in order. After the last one it answers 200. */
    void willAnswer(Integer... statuses) {
        messages.clear();
        arrivedAtNanos.clear();
        answers.clear();
        answers.addAll(List.of(statuses));
    }

    /** Every request to this address gets this JSON. */
    void willShow(String address, String json) {
        pages.put(address, json);
    }

    private synchronized void answer(HttpExchange exchange) throws IOException {
        arrivedAtNanos.add(System.nanoTime());
        String body = new String(exchange.getRequestBody().readAllBytes());
        messages.add(exchange.getRequestMethod() + " " + exchange.getRequestURI() + " " + body);
        int status = answers.isEmpty() ? 200 : answers.remove();
        if (status == NO_REPLY) {
            return;
        }
        byte[] json = pages.getOrDefault(exchange.getRequestURI().toString(), "").getBytes();
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, 0);
        exchange.getResponseBody().write(json);
        exchange.close();
    }
}
