package com.cherrytest.mini.prices.adapter;

import java.util.List;
import org.jspecify.annotations.Nullable;

record TestRecord(String name, boolean passed, long durationMs, @Nullable String message, List<Attachment> attachments) {
    TestRecord {
        attachments = List.copyOf(attachments);
    }

    record Attachment(String name, String path, String mediaType) {}
}
