package io.loom.next.bootstrap;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class NodeInfo {
    final String nodeId, serverVersion, protocolVersion, registration, federationMode;
    final int capabilityCount;
    NodeInfo(String raw) throws JSONException {
        JSONObject json = new JSONObject(raw);
        nodeId = required(json, "nodeId");
        serverVersion = required(json, "serverVersion");
        protocolVersion = required(json, "protocolVersion");
        registration = required(json, "registration");
        federationMode = required(json, "federationMode");
        JSONArray caps = json.getJSONArray("capabilities");
        for (int i = 0; i < caps.length(); i++) {
            if (!(caps.get(i) instanceof String)) throw new JSONException("Invalid capability");
        }
        capabilityCount = caps.length();
    }
    private static String required(JSONObject json, String key) throws JSONException {
        Object value = json.get(key);
        if (!(value instanceof String) || ((String) value).trim().isEmpty())
            throw new JSONException("Invalid field: " + key);
        return (String) value;
    }
    String display() {
        return "Node ID: " + nodeId + "\nServer: " + serverVersion + "\nProtocol: " + protocolVersion +
                "\nRegistration: " + registration + "\nFederation: " + federationMode + "\nCapabilities: " + capabilityCount;
    }
}
