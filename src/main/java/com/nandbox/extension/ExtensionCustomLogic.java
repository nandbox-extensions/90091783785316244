package com.nandbox.extension;

import com.nandbox.bots.api.Nandbox;
import com.nandbox.bots.api.NandboxClient;
import com.nandbox.bots.api.data.*;
import com.nandbox.bots.api.inmessages.*;
import com.nandbox.bots.api.outmessages.*;
import com.nandbox.bots.api.util.*;
import com.nandbox.bots.api.test.*;
import com.nandbox.extension.ExtensionAdapter;

import java.io.FileInputStream;
import java.io.IOException;
import java.util.Properties;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import net.minidev.json.JSONArray;
import net.minidev.json.JSONObject;
import net.minidev.json.parser.JSONParser;

public class ExtensionCustomLogic extends ExtensionAdapter {

    private static final String TABLE_NAME = "google_form_responses";
    private static final String ADMIN_USER_ID = "90092883306759582";

    private Nandbox.Api api;

    private static class PendingRequest {
        String chatId;
        String userId;
        String appId;
        Integer chatSettings;
        String action;
        String documentId;

        PendingRequest(String chatId, String userId, String appId, Integer chatSettings, String action, String documentId) {
            this.chatId = chatId;
            this.userId = userId;
            this.appId = appId;
            this.chatSettings = chatSettings;
            this.action = action;
            this.documentId = documentId;
        }
    }

    private final Map<String, PendingRequest> pendingRequests = new ConcurrentHashMap<String, PendingRequest>();

    public static void main(String[] args) throws Exception {
        String TOKEN = "";
        Properties properties = new Properties();
        FileInputStream input = null;

        try {
            input = new FileInputStream("config.properties");
            properties.load(input);
            TOKEN = properties.getProperty("Token");
        } catch (IOException e) {
            e.printStackTrace();
        } finally {
            if (input != null) {
                try {
                    input.close();
                } catch (IOException e) {
                }
            }
        }

        NandboxClient client = NandboxClient.get();
        client.connect(TOKEN, new ExtensionCustomLogic());
    }

    @Override
    public void onConnect(Nandbox.Api api) {
        this.api = api;
    }

    @Override
    public void onReceive(IncomingMessage incomingMsg) {
        if (incomingMsg == null) {
            return;
        }

        String text = incomingMsg.getText();
        if (text == null) {
            return;
        }

        Chat chat = incomingMsg.getChat();
        User from = incomingMsg.getFrom();
        if (chat == null || from == null) {
            return;
        }

        String chatId = chat.getId();
        String userId = from.getId();
        String appId = incomingMsg.getAppId();
        Integer chatSettings = incomingMsg.getChatSettings();

        if (chatId == null || userId == null || appId == null) {
            return;
        }

        if (!ADMIN_USER_ID.equals(userId)) {
            if (startsWithCommand(text)) {
                sendTextSafe(chatId, "Unauthorized.", userId, chatSettings, appId);
            }
            return;
        }

        String trimmed = text.trim();
        if ("/list".equals(trimmed)) {
            String ref = Utils.getUniqueId();
            pendingRequests.put(ref, new PendingRequest(chatId, userId, appId, chatSettings, "list", null));
            DatabaseService.getInstance().list(this.api, TABLE_NAME, ref);
            return;
        }

        if (trimmed.startsWith("/get")) {
            String id = parseSecondToken(trimmed, "/get");
            if (id == null) {
                sendTextSafe(chatId, "Usage: /get <id>", userId, chatSettings, appId);
                return;
            }
            String ref = Utils.getUniqueId();
            pendingRequests.put(ref, new PendingRequest(chatId, userId, appId, chatSettings, "get", id));
            DatabaseService.getInstance().get(this.api, id, TABLE_NAME, ref);
            return;
        }

        if (trimmed.startsWith("/delete")) {
            String id = parseSecondToken(trimmed, "/delete");
            if (id == null) {
                sendTextSafe(chatId, "Usage: /delete <id>", userId, chatSettings, appId);
                return;
            }
            String ref = Utils.getUniqueId();
            pendingRequests.put(ref, new PendingRequest(chatId, userId, appId, chatSettings, "delete", id));
            DatabaseService.getInstance().delete(this.api, id, TABLE_NAME, ref);
            return;
        }
    }

    @Override
    public void onWebhookEvent(WebhookBody webhookBody) {
        if (webhookBody == null) {
            return;
        }

        Object body = null;
        try {
            body = webhookBody.getBody();
        } catch (Throwable t) {
            body = null;
        }

        JSONObject doc = new JSONObject();
        doc.put("source", "google_form_webhook");
        doc.put("received_at", new Long(System.currentTimeMillis()));

        if (body == null) {
            doc.put("payload_missing", Boolean.TRUE);
            doc.put("payload", new JSONObject());
        } else {
            doc.put("payload_missing", Boolean.FALSE);
            doc.put("payload", normalizeJsonValue(body));
        }

        String id = Utils.getUniqueId();
        String ref = Utils.getUniqueId();

        pendingRequests.put(ref, new PendingRequest(null, ADMIN_USER_ID, null, null, "webhook_set", id));
        DatabaseService.getInstance().set(this.api, doc, TABLE_NAME, id, ref);
    }

    @Override
    public void onExtensionDocResponse(ExtensionDocResponse extensionDocResponse) {
        if (extensionDocResponse == null) {
            return;
        }

        String ref = null;
        try {
            ref = extensionDocResponse.getRef();
        } catch (Throwable t) {
            ref = null;
        }

        PendingRequest pr = null;
        if (ref != null) {
            pr = pendingRequests.remove(ref);
        }

        if (pr == null) {
            return;
        }

        if ("webhook_set".equals(pr.action)) {
            String adminChatId = ADMIN_USER_ID;
            String adminAppId = safeGetAppId(extensionDocResponse);
            if (adminAppId == null) {
                adminAppId = "";
            }
            sendTextSafe(adminChatId, "New form response received. Record ID: " + pr.documentId, ADMIN_USER_ID, null, adminAppId);
            return;
        }

        if (pr.chatId == null || pr.userId == null || pr.appId == null) {
            return;
        }

        if ("list".equals(pr.action)) {
            JSONArray docs = null;
            try {
                docs = extensionDocResponse.getDocs();
            } catch (Throwable t) {
                docs = null;
            }
            String msg = buildListMessage(docs);
            sendTextSafe(pr.chatId, msg, pr.userId, pr.chatSettings, pr.appId);
            return;
        }

        if ("get".equals(pr.action)) {
            Object docObj = null;
            try {
                docObj = extensionDocResponse.getDoc();
            } catch (Throwable t) {
                docObj = null;
            }

            if (docObj == null) {
                sendTextSafe(pr.chatId, "Not found: " + pr.documentId, pr.userId, pr.chatSettings, pr.appId);
                return;
            }

            String rendered = renderFullDocument(docObj);
            if (rendered.length() > 3500) {
                rendered = rendered.substring(0, 3500) + "...";
            }
            sendTextSafe(pr.chatId, rendered, pr.userId, pr.chatSettings, pr.appId);
            return;
        }

        if ("delete".equals(pr.action)) {
            sendTextSafe(pr.chatId, "Deleted (if existed): " + pr.documentId, pr.userId, pr.chatSettings, pr.appId);
            return;
        }
    }

    private String safeGetAppId(ExtensionDocResponse extensionDocResponse) {
        try {
            String a = extensionDocResponse.getAppId();
            if (a != null) {
                return a;
            }
        } catch (Throwable t) {
        }
        return null;
    }

    private boolean startsWithCommand(String text) {
        if (text == null) {
            return false;
        }
        String t = text.trim();
        return t.startsWith("/");
    }

    private String parseSecondToken(String text, String command) {
        if (text == null || command == null) {
            return null;
        }
        String t = text.trim();
        if (!t.startsWith(command)) {
            return null;
        }
        if (t.length() == command.length()) {
            return null;
        }
        char c = t.charAt(command.length());
        if (c != ' ' && c != '\t' && c != '\n' && c != '\r') {
            return null;
        }
        String rest = t.substring(command.length()).trim();
        if (rest.length() == 0) {
            return null;
        }
        int space = indexOfWhitespace(rest);
        if (space < 0) {
            return rest;
        }
        String token = rest.substring(0, space).trim();
        if (token.length() == 0) {
            return null;
        }
        return token;
    }

    private int indexOfWhitespace(String s) {
        if (s == null) {
            return -1;
        }
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r') {
                return i;
            }
        }
        return -1;
    }

    private void sendTextSafe(String chatId, String text, String toUserId, Integer chatSettings, String appId) {
        if (this.api == null) {
            return;
        }
        if (chatId == null || toUserId == null || appId == null) {
            return;
        }
        String reference = Utils.getUniqueId();
        Integer webPagePreview = new Integer(0);
        Boolean disableNotification = Boolean.FALSE;
        this.api.sendText(chatId, text, reference, null, toUserId, webPagePreview, disableNotification, chatSettings, null, null, null, appId);
    }

    private Object normalizeJsonValue(Object body) {
        if (body == null) {
            return new JSONObject();
        }

        if (body instanceof JSONObject) {
            return (JSONObject) body;
        }
        if (body instanceof JSONArray) {
            return (JSONArray) body;
        }

        if (body instanceof String) {
            String s = ((String) body).trim();
            if (looksLikeJson(s)) {
                JSONParser p = new JSONParser(JSONParser.MODE_PERMISSIVE);
                try {
                    Object parsed = p.parse(s);
                    if (parsed instanceof JSONObject || parsed instanceof JSONArray) {
                        return parsed;
                    }
                } catch (Exception e) {
                }
            }
            JSONObject wrap = new JSONObject();
            wrap.put("text", truncate(s, 4000));
            return wrap;
        }

        if (body instanceof Number || body instanceof Boolean) {
            return body;
        }

        JSONObject wrap = new JSONObject();
        wrap.put("value", truncate(String.valueOf(body), 4000));
        wrap.put("type", body.getClass().getName());
        return wrap;
    }

    private boolean looksLikeJson(String s) {
        if (s == null) {
            return false;
        }
        String t = s.trim();
        if (t.length() == 0) {
            return false;
        }
        return (t.startsWith("{") && t.endsWith("}")) || (t.startsWith("[") && t.endsWith("]"));
    }

    private String buildListMessage(JSONArray docs) {
        if (docs == null || docs.size() == 0) {
            return "No saved responses.";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("Saved responses (");
        sb.append(docs.size());
        sb.append("):\n");

        int limit = docs.size();
        if (limit > 20) {
            limit = 20;
        }

        int added = 0;
        for (int i = 0; i < limit; i++) {
            Object item = docs.get(i);
            DocPreview pv = extractPreview(item);
            sb.append("- ");
            if (pv.id != null) {
                sb.append(pv.id);
            } else {
                sb.append("(no_id)");
            }
            sb.append(": ");
            sb.append(pv.preview);
            sb.append("\n");
            added++;
        }

        if (added == 0) {
            sb.append("(Unable to parse saved items; try /get <id> if you know it.)");
        } else if (docs.size() > limit) {
            sb.append("... and ");
            sb.append(docs.size() - limit);
            sb.append(" more");
        }

        return sb.toString();
    }

    private static class DocPreview {
        String id;
        String preview;

        DocPreview(String id, String preview) {
            this.id = id;
            this.preview = preview;
        }
    }

    private DocPreview extractPreview(Object item) {
        JSONObject obj = normalizeDocItemToObject(item);
        if (obj != null) {
            String id = extractId(obj);
            String preview = previewFromDoc(obj);
            return new DocPreview(id, preview);
        }

        String fallback = truncate(String.valueOf(item), 180);
        return new DocPreview(null, fallback);
    }

    private JSONObject normalizeDocItemToObject(Object item) {
        if (item == null) {
            return null;
        }
        if (item instanceof JSONObject) {
            return (JSONObject) item;
        }
        if (item instanceof String) {
            String s = ((String) item).trim();
            if (looksLikeJson(s)) {
                JSONParser p = new JSONParser(JSONParser.MODE_PERMISSIVE);
                try {
                    Object parsed = p.parse(s);
                    if (parsed instanceof JSONObject) {
                        return (JSONObject) parsed;
                    }
                } catch (Exception e) {
                }
            }
            return null;
        }
        return null;
    }

    private String extractId(JSONObject obj) {
        if (obj == null) {
            return null;
        }
        Object id = obj.get("id");
        if (id == null) {
            id = obj.get("_id");
        }
        if (id == null) {
            id = obj.get("doc_id");
        }
        if (id == null) {
            return null;
        }
        String s = String.valueOf(id);
        if (s == null) {
            return null;
        }
        s = s.trim();
        if (s.length() == 0 || "null".equalsIgnoreCase(s)) {
            return null;
        }
        return s;
    }

    private String previewFromDoc(JSONObject obj) {
        if (obj == null) {
            return "(empty)";
        }

        Object payload = obj.get("payload");
        if (payload == null) {
            payload = obj.get("data");
        }

        String pv = previewFromAny(payload);
        if (pv == null || pv.length() == 0) {
            pv = truncate(obj.toJSONString(), 180);
        }
        return pv;
    }

    private String previewFromAny(Object val) {
        if (val == null) {
            return "(no payload)";
        }
        if (val instanceof String) {
            String s = ((String) val).trim();
            if (s.length() == 0) {
                return "(empty)";
            }
            return truncate(s, 180);
        }
        if (val instanceof JSONObject) {
            JSONObject o = (JSONObject) val;
            Object summary = o.get("summary");
            if (summary != null) {
                return truncate(String.valueOf(summary), 180);
            }
            return truncate(o.toJSONString(), 180);
        }
        if (val instanceof JSONArray) {
            JSONArray a = (JSONArray) val;
            if (a.size() == 0) {
                return "[]";
            }
            return truncate(a.toJSONString(), 180);
        }
        return truncate(String.valueOf(val), 180);
    }

    private String renderFullDocument(Object docObj) {
        if (docObj == null) {
            return "(empty)";
        }

        if (docObj instanceof JSONObject) {
            return ((JSONObject) docObj).toJSONString();
        }
        if (docObj instanceof JSONArray) {
            return ((JSONArray) docObj).toJSONString();
        }
        if (docObj instanceof String) {
            String s = ((String) docObj).trim();
            if (looksLikeJson(s)) {
                JSONParser p = new JSONParser(JSONParser.MODE_PERMISSIVE);
                try {
                    Object parsed = p.parse(s);
                    if (parsed instanceof JSONObject) {
                        return ((JSONObject) parsed).toJSONString();
                    }
                    if (parsed instanceof JSONArray) {
                        return ((JSONArray) parsed).toJSONString();
                    }
                } catch (Exception e) {
                }
            }
            return s;
        }

        return String.valueOf(docObj);
    }

    private String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        if (s.length() <= max) {
            return s;
        }
        return s.substring(0, max) + "...";
    }
}
