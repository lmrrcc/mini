package com.cherrytest.mini.prices.adapter;

import java.io.IOException;
import java.io.PrintStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

public final class PricesAdapter {
    private static final AtomicReference<@Nullable String> SIGNAL = new AtomicReference<>();

    private PricesAdapter() {}

    public static void main(String[] arguments) throws IOException, InterruptedException {
        PrintStream out = new PrintStream(System.out, true, StandardCharsets.UTF_8);
        String operation = arguments.length == 0 ? "" : arguments[arguments.length - 1];
        switch (operation) {
            case "describe" -> out.println(Http.JSON.writeValueAsString(describe()));
            case "run" -> {
                JsonNode request = Http.JSON.readTree(System.in.readAllBytes());
                AtomicReference<@Nullable ObjectNode> response = new AtomicReference<>();
                Thread worker = Thread.ofPlatform().name("prices-adapter").start(() -> response.set(runSafely(request)));
                interruptOnSignals(worker);
                worker.join();
                ObjectNode result = response.get();
                out.println(Http.JSON.writeValueAsString(result == null ? failure("adapter produced no response") : result));
            }
            default -> {
                System.err.println("unsupported operation");
                System.exit(1);
            }
        }
    }

    static String interruption() {
        String signal = SIGNAL.get();
        return "test phase interrupted by signal " + (signal == null ? "" : signal);
    }

    static ObjectNode describe() {
        ObjectNode description = Http.JSON.createObjectNode();
        description.put("protocol", 1);
        description.put("name", "mini-prices");
        ArrayNode phases = description.putArray("phases");
        List.of("integration", "functional", "visual").forEach(phases::add);
        ArrayNode executions = description.putArray("execution");
        List.of("local", "container").forEach(executions::add);
        return description;
    }

    private static ObjectNode runSafely(JsonNode request) {
        try {
            return new PriceRun(request).run();
        } catch (IOException | RuntimeException failure) {
            return failure(String.valueOf(failure.getMessage()));
        }
    }

    private static ObjectNode failure(String message) {
        ObjectNode response = Http.JSON.createObjectNode();
        response.put("protocol", 1);
        response.put("success", false);
        response.putArray("tests");
        response.putArray("coverage");
        response.putArray("diagnostics").add(message);
        return response;
    }

    private static void interruptOnSignals(Thread worker) {
        try {
            Class<?> signalType = Class.forName("sun.misc.Signal");
            Class<?> handlerType = Class.forName("sun.misc.SignalHandler");
            Constructor<?> constructor = signalType.getConstructor(String.class);
            Method handle = signalType.getMethod("handle", signalType, handlerType);
            Method number = signalType.getMethod("getNumber");
            Object handler = Proxy.newProxyInstance(
                    handlerType.getClassLoader(), new Class<?>[] {handlerType}, (proxy, method, received) -> {
                        if (method.getName().equals("handle") && received != null && received.length == 1) {
                            SIGNAL.compareAndSet(null, String.valueOf(number.invoke(received[0])));
                            worker.interrupt();
                        }
                        return null;
                    });
            for (String name : List.of("TERM", "INT")) {
                handle.invoke(null, constructor.newInstance(name), handler);
            }
        } catch (ReflectiveOperationException failure) {
            Throwable cause = failure instanceof InvocationTargetException target && target.getCause() != null
                    ? target.getCause()
                    : failure;
            throw new AdapterFailure("install signal handlers: " + cause.getMessage(), cause);
        }
    }
}
