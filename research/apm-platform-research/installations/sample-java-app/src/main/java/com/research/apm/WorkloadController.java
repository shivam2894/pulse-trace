package com.research.apm;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.*;
import java.util.concurrent.*;

@RestController
@RequestMapping("/api")
public class WorkloadController {

    private final OrderRepository orderRepository;
    private final JdbcTemplate jdbcTemplate;
    private final RestTemplate restTemplate;
    private final HttpClient jdkHttpClient = HttpClient.newHttpClient();
    private final Object lock = new Object();

    @Value("${server.port:8089}")
    private int serverPort;

    public WorkloadController(OrderRepository orderRepository, JdbcTemplate jdbcTemplate, RestTemplate restTemplate) {
        this.orderRepository = orderRepository;
        this.jdbcTemplate = jdbcTemplate;
        this.restTemplate = restTemplate;
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        return Map.of("status", "UP", "timestamp", System.currentTimeMillis());
    }

    @PostMapping("/orders")
    public OrderEntity createOrder(@RequestParam(defaultValue = "widget") String item,
                                   @RequestParam(defaultValue = "1") int quantity) {
        return orderRepository.save(new OrderEntity(item, quantity, quantity * 19.99));
    }

    @GetMapping("/orders")
    public List<OrderEntity> listOrders() {
        return orderRepository.findAll();
    }

    @GetMapping("/slow")
    public Map<String, Object> slow(@RequestParam(defaultValue = "800") long delayMs) throws InterruptedException {
        Thread.sleep(delayMs);
        List<OrderEntity> orders = orderRepository.findAll();
        return Map.of("sleptMs", delayMs, "orderCount", orders.size());
    }

    @GetMapping("/sql-error")
    public String sqlError() {
        jdbcTemplate.queryForList("SELECT * FROM non_existent_table_for_apm_test");
        return "ok";
    }

    @GetMapping("/error")
    public String appError() {
        throw new IllegalStateException("Simulated APM application exception");
    }

    @GetMapping("/external")
    public Map<String, Object> externalCall() throws Exception {
        String baseUrl = "http://127.0.0.1:" + serverPort;
        String downstream = restTemplate.getForObject(baseUrl + "/api/downstream", String.class);
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/orders"))
                .GET()
                .build();
        HttpResponse<String> resp = jdkHttpClient.send(req, HttpResponse.BodyHandlers.ofString());
        return Map.of("downstream", Objects.requireNonNullElse(downstream, ""), "ordersStatus", resp.statusCode());
    }

    @GetMapping("/downstream")
    public Map<String, Object> downstream() throws InterruptedException {
        Thread.sleep(45);
        long count = orderRepository.count();
        return Map.of("service", "downstream-endpoint", "count", count);
    }

    @GetMapping("/memory-pressure")
    public Map<String, Object> memoryPressure(@RequestParam(defaultValue = "32") int megabytes) {
        List<byte[]> chunks = new ArrayList<>();
        for (int i = 0; i < megabytes; i++) {
            chunks.add(new byte[1024 * 1024]);
        }
        int totalBytes = chunks.stream().mapToInt(b -> b.length).sum();
        chunks.clear();
        System.gc();
        return Map.of("allocatedMb", megabytes, "totalBytes", totalBytes);
    }

    @GetMapping("/thread-activity")
    public Map<String, Object> threadActivity() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Callable<Integer>> tasks = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            tasks.add(() -> {
                synchronized (lock) {
                    Thread.sleep(30);
                }
                return idx;
            });
        }
        List<Future<Integer>> futures = pool.invokeAll(tasks);
        pool.shutdown();
        return Map.of("completedTasks", futures.size());
    }
}
