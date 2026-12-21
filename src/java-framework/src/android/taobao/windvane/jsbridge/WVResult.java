package android.taobao.windvane.jsbridge;

/** A windvane plugin call's result: "SUCCESS"/"FAIL" plus a data payload (usually JSON). */
public class WVResult {
    public static final String SUCCESS = "SUCCESS";
    public static final String FAIL = "FAIL";
    private String result = SUCCESS;
    private String data;

    public WVResult() {}
    public WVResult(String data) { this.data = data; }

    public void setData(String data) { this.data = data; }
    public String getData() { return data; }
    public void setResult(String result) { this.result = result; }
    public String getResult() { return result; }
    public boolean isSuccess() { return SUCCESS.equals(result); }

    String toJson() {
        StringBuilder sb = new StringBuilder("{\"result\":\"").append(result).append('"');
        if (data != null) sb.append(",\"data\":").append(data.startsWith("{") || data.startsWith("[") ? data : "\"" + escape(data) + "\"");
        return sb.append('}').toString();
    }
    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r");
    }
}
