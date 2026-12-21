package android.taobao.windvane.jsbridge;

/** A windvane plugin call's result: "SUCCESS"/"FAIL" plus a data payload (usually JSON). */
public class WVResult {
    public static final String SUCCESS = "SUCCESS";
    public static final String FAIL = "FAIL";
    private String result = SUCCESS;
    private String data;
    private final java.util.LinkedHashMap<String, String> dataMap = new java.util.LinkedHashMap<>();

    public WVResult() {}
    public WVResult(String data) { this.data = data; }

    public void setData(String data) { this.data = data; dataMap.clear(); }
    public void addData(String key, String value) { if (key != null) dataMap.put(key, value); }
    public void addData(String key, Object value) { if (key != null && value != null) dataMap.put(key, String.valueOf(value)); }
    public void addData(String key, org.json.JSONArray value) { if (key != null && value != null) dataMap.put(key, value.toString()); }
    public void addData(String key, org.json.JSONObject value) { if (key != null && value != null) dataMap.put(key, value.toString()); }
    public void setData(org.json.JSONObject data) { this.data = data == null ? null : data.toString(); dataMap.clear(); }
    public String getData() { return dataMap.isEmpty() ? data : dataJson(); }
    private String dataJson() {
        StringBuilder sb = new StringBuilder("{");
        for (java.util.Map.Entry<String, String> e : dataMap.entrySet()) {
            if (sb.length() > 1) sb.append(',');
            sb.append('"').append(escape(e.getKey())).append("\":");
            if (e.getValue() == null) sb.append("null");
            else sb.append('"').append(escape(e.getValue())).append('"');
        }
        return sb.append('}').toString();
    }
    public void setResult(String result) { this.result = result; }
    public String getResult() { return result; }
    public boolean isSuccess() { return SUCCESS.equals(result); }

    String toJson() {
        StringBuilder sb = new StringBuilder("{\"result\":\"").append(result).append('"');
        String d = getData();
        if (d != null) sb.append(",\"data\":").append(d.startsWith("{") || d.startsWith("[") ? d : "\"" + escape(d) + "\"");
        return sb.append('}').toString();
    }
    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r");
    }
}
