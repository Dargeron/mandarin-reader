package com.dargeron.mandarinreader.engine;

/**
 * What the app knows about one translation engine. Limits are starting points: the throttle follows what
 * the service answers. A limit of 0 means "none known".
 *
 * @param key      which saved API key it uses; engines of one provider share it
 * @param extras   optional request fields as JSON, dropped if the service rejects them
 * @param batch    most lines per request
 * @param parallel most requests at once
 * @param reset    when a daily quota starts again
 */
public record EngineSpec(String id, String name, Protocol protocol, String key, String url, String model,
                         String extras, int batch, int parallel, int perMinute, int tokensPerMinute,
                         int perDay, Reset reset, boolean free) {

    public enum Protocol {GEMINI, CHAT, DEVICE}

    public enum Reset {MIDNIGHT_PACIFIC, MIDNIGHT_UTC, ROLLING}

    public boolean online() {
        return protocol != Protocol.DEVICE;
    }

    public EngineSpec at(String newUrl, String newModel) {
        return new EngineSpec(id, name, protocol, key, newUrl, newModel, extras, batch, parallel, perMinute,
                tokensPerMinute, perDay, reset, free);
    }
}
