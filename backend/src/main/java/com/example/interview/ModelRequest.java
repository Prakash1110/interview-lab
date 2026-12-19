package com.example.interview;

import java.util.Map;

/** Vendor-neutral structured output request. The context may include private interview data. */
record ModelRequest(String name, Map<String, Object> schema, String instructions, Object context, boolean background) {
    @Override
    public String toString() {
        return "ModelRequest[" + name + "]";
    }
}
