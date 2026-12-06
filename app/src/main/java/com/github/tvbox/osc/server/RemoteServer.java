package com.github.tvbox.osc.server;

import static com.github.tvbox.osc.util.RegexUtils.getPattern;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Environment;
import android.text.TextUtils;
import android.util.Base64;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.bean.VodInfo;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.event.ServerEvent;
import com.github.tvbox.osc.receiver.PushReceiver;
import com.github.tvbox.osc.util.FileUtils;
import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.OkGoHelper;
import com.github.tvbox.osc.util.Proxy;
import com.google.gson.JsonArray;
import com.google.gson.Gson;
import com.google.gson.JsonObject;

import org.greenrobot.eventbus.EventBus;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Comparator;
import java.util.Date;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import fi.iki.elonen.NanoHTTPD;

/**
 * @author pj567
 * @date :2021/1/5
 * @description:
 */
public class RemoteServer extends NanoHTTPD {
    private Context mContext;
    public static int serverPort = 9978;
    private boolean isStarted = false;
    private DataReceiver mDataReceiver;
    public static String m3u8Content;
    private static volatile int transferProgress;
    private static volatile String transferProgressName = "";
    private ArrayList<RequestProcess> getRequestList = new ArrayList<>();
    private ArrayList<RequestProcess> postRequestList = new ArrayList<>();

    public RemoteServer(int port, Context context) {
        super(port);
        mContext = context;
        addGetRequestProcess();
        addPostRequestProcess();
    }

    private void addGetRequestProcess() {
        getRequestList.add(new RawRequestProcess(this.mContext, "/", R.raw.index, NanoHTTPD.MIME_HTML));
        getRequestList.add(new RawRequestProcess(this.mContext, "/index.html", R.raw.index, NanoHTTPD.MIME_HTML));
        getRequestList.add(new RawRequestProcess(this.mContext, "/style.css", R.raw.style, "text/css"));
        getRequestList.add(new RawRequestProcess(this.mContext, "/ui.css", R.raw.ui, "text/css"));
        getRequestList.add(new RawRequestProcess(this.mContext, "/jquery.js", R.raw.jquery, "application/x-javascript"));
        getRequestList.add(new RawRequestProcess(this.mContext, "/script.js", R.raw.script, "application/x-javascript"));
        getRequestList.add(new RawRequestProcess(this.mContext, "/transfer.html", R.raw.transfer, NanoHTTPD.MIME_HTML));
        getRequestList.add(new RawRequestProcess(this.mContext, "/favicon.ico", R.drawable.app_icon, "image/x-icon"));
        getRequestList.add(new CacheRequestProcess());
    }

    private void addPostRequestProcess() {
        postRequestList.add(new InputRequestProcess(this));
        postRequestList.add(new CacheRequestProcess());
    }

    @Override
    public void start(int timeout, boolean daemon) throws IOException {
        isStarted = true;
        super.start(timeout, daemon);
        EventBus.getDefault().post(new ServerEvent(ServerEvent.SERVER_SUCCESS));
    }

    @Override
    public void stop() {
        super.stop();
        isStarted = false;
    }

    private Response getProxy(Object[] rs){
        try {
            if (rs == null || rs.length < 3) {
                LOG.e("echo-proxy error: empty proxy result");
                return NanoHTTPD.newFixedLengthResponse(Response.Status.INTERNAL_ERROR, NanoHTTPD.MIME_PLAINTEXT, "500");
            }
            if (rs[0] instanceof NanoHTTPD.Response) return (NanoHTTPD.Response) rs[0];
            int code = (int) rs[0];
            String mime = (String) rs[1];
            InputStream stream = rs[2] != null ? (InputStream) rs[2] : null;
            Response response = NanoHTTPD.newChunkedResponse(
                    Response.Status.lookup(code),
                    mime,
                    stream
            );
            // 添加头部信息
            if (rs.length >= 4 && rs[3] instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, String> mapHeader = (Map<String, String>) rs[3];
                if(!mapHeader.isEmpty()){
                    for (String key : mapHeader.keySet()) {
                        response.addHeader(key, mapHeader.get(key));
                    }
                }
            }
            return response;
        } catch (Throwable th) {
            LOG.e("echo-proxy error: " + th.getMessage());
            return NanoHTTPD.newFixedLengthResponse(Response.Status.INTERNAL_ERROR, NanoHTTPD.MIME_PLAINTEXT, "500");
        }
    }

    @Override
    public Response serve(IHTTPSession session) {
        EventBus.getDefault().post(new ServerEvent(ServerEvent.SERVER_CONNECTION));
        if (!session.getUri().isEmpty()) {
            String fileName = session.getUri().trim();
            if (fileName.indexOf('?') >= 0) {
                fileName = fileName.substring(0, fileName.indexOf('?'));
            }
            if (session.getMethod() == Method.GET) {
                if (isProxyRequest(fileName, session.getParms())) {
                    return handleProxy(session);
                }
                for (RequestProcess process : getRequestList) {
                    if (process.isRequest(session, fileName)) {
                        return process.doResponse(session, fileName, session.getParms(), null);
                    }
                }
                if (fileName.equals("/transfer/files")) {
                    return transferFiles();
                }
                if (fileName.equals("/transfer/progress")) {
                    JsonObject progress = new JsonObject();
                    progress.addProperty("name", transferProgressName);
                    progress.addProperty("progress", transferProgress);
                    return NanoHTTPD.newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", progress.toString());
                }
                if (fileName.startsWith("/file/")) {
                    // 任何异常都返回合法 JSON，避免连接被中断导致手机端网页永久卡在"加载中"
                    try {
                        String f = fileName.substring(6);
                        return serveLocalFile(mContext, f);
                    } catch (Throwable th) {
                        return storageErrorResponse("文件访问异常：" + (th.getMessage() == null ? th.toString() : th.getMessage()));
                    }
                } else if (fileName.startsWith("/diag")) {
                    // 手机浏览器访问 /diag 可查看存储权限与目录的真实状态，用于排查"提示无权限"
                    try {
                        return NanoHTTPD.newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", diagJson(mContext));
                    } catch (Throwable th) {
                        return storageErrorResponse("诊断失败：" + (th.getMessage() == null ? th.toString() : th.getMessage()));
                    }
                } else if (fileName.startsWith("/log")) {
                    // 手机浏览器访问 /log：运行状态 + 存储权限 + 最近崩溃，一个页面看全
                    try {
                        return NanoHTTPD.newFixedLengthResponse(Response.Status.OK, "text/plain; charset=utf-8", runtimeReport(mContext));
                    } catch (Throwable th) {
                        return NanoHTTPD.newFixedLengthResponse(Response.Status.OK, "text/plain; charset=utf-8", "生成报告失败: " + th.getMessage());
                    }
                } else if (fileName.equals("/dns-query")) {
                    String name = session.getParms().get("name");
                    byte[] rs = null;
                    try {
                        rs = OkGoHelper.dnsOverHttps.lookupHttpsForwardSync(name);
                    } catch (Throwable th) {
                        rs = new byte[0];
                    }
                    return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, "application/dns-message", new ByteArrayInputStream(rs), rs.length);
                } else if (fileName.startsWith("/push/")) {
                    String url = fileName.substring(6);
                    if (url.startsWith("b64:")) {
                        try {
                            url = new String(Base64.decode(url.substring(4), Base64.DEFAULT | Base64.URL_SAFE | Base64.NO_WRAP), "UTF-8");
                        } catch (UnsupportedEncodingException e) {
                            e.printStackTrace();
                        }
                    } else {
                        url = URLDecoder.decode(url);
                    }
                    PushReceiver.send(mContext, url);
                    return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, NanoHTTPD.MIME_PLAINTEXT, "ok");    
                } else if (fileName.equals("/action")) {
                    return handleAction(session.getParms());
                } else if (fileName.equals("/media")) {
                    return handleMedia();
                }  else if (fileName.startsWith("/proxyM3u8")) {
//                    com.github.tvbox.osc.util.LOG.i("echo-proxyM3u8 length:" + (m3u8Content == null ? 0 : m3u8Content.length()));
                    return NanoHTTPD.newFixedLengthResponse(Response.Status.OK, "application/vnd.apple.mpegurl", m3u8Content == null ? "" : m3u8Content);
                }
                 else if (fileName.startsWith("/dash/")) {
                    String dashData = App.getInstance().getDashData();
                    try {
                        String data = new String(Base64.decode(dashData, Base64.DEFAULT | Base64.NO_WRAP), "UTF-8");
                        return NanoHTTPD.newFixedLengthResponse(
                                Response.Status.OK,
                                "application/dash+xml",
                                data
                        );
                    } catch (Throwable th) {
                        return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.INTERNAL_ERROR, NanoHTTPD.MIME_PLAINTEXT, dashData);
                    }
                }
            } else if (session.getMethod() == Method.POST) {
                Map<String, String> files = new HashMap<String, String>();
                try {
                    if (session.getHeaders().containsKey("content-type")) {
                        String hd = session.getHeaders().get("content-type");
                        if (hd != null) {
                            // cuke: 修正中文乱码问题
                            if (hd.toLowerCase().contains("multipart/form-data") && !hd.toLowerCase().contains("charset=")) {
                                Matcher matcher = getPattern("[ |\t]*(boundary[ |\t]*=[ |\t]*['|\"]?[^\"^'^;^,]*['|\"]?)", Pattern.CASE_INSENSITIVE).matcher(hd);
                                String boundary = matcher.find() ? matcher.group(1) : null;
                                if (boundary != null) {
                                    session.getHeaders().put("content-type", "multipart/form-data; charset=utf-8; " + boundary);
                                }
                            }
                        }
                    }
                    session.parseBody(files);
                } catch (IOException IOExc) {
                    return createPlainTextResponse(NanoHTTPD.Response.Status.INTERNAL_ERROR, "SERVER INTERNAL ERROR: IOException: " + IOExc.getMessage());
                } catch (NanoHTTPD.ResponseException rex) {
                    return createPlainTextResponse(rex.getStatus(), rex.getMessage());
                }
                for (RequestProcess process : postRequestList) {
                    if (process.isRequest(session, fileName)) {
                        return process.doResponse(session, fileName, session.getParms(), files);
                    }
                }
                try {
                    Map<String, String> params = session.getParms();
                    if (fileName.equals("/transfer/progress")) {
                        transferProgressName = safeTransferName(params.get("name"));
                        try { transferProgress = Math.max(0, Math.min(100, Integer.parseInt(params.get("progress")))); }
                        catch (Throwable ignored) { transferProgress = 0; }
                        return NanoHTTPD.newFixedLengthResponse(Response.Status.OK, NanoHTTPD.MIME_PLAINTEXT, "OK");
                    } else if (fileName.equals("/transfer/upload")) {
                        String name = safeTransferName(params.get("name"));
                        for (String k : files.keySet()) {
                            if ("file".equals(k) || k.startsWith("files-")) {
                                String tmpFile = files.get(k);
                                File tmp = new File(tmpFile);
                                if (!name.isEmpty() && tmp.exists()) {
                                    synchronized (RemoteServer.class) {
                                        File target = uniqueTransferFile(name);
                                        target.createNewFile();
                                        FileUtils.copyFile(tmp, target);
                                    }
                                    transferProgress = 100;
                                }
                                if (tmp.exists()) tmp.delete();
                            }
                        }
                        return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, NanoHTTPD.MIME_PLAINTEXT, "OK");
                    } else if (fileName.equals("/transfer/delete")) {
                        String name = safeTransferName(params.get("name"));
                        if (!name.isEmpty()) {
                            File target = new File(getTransferDirectory(), name);
                            if (target.exists() && target.isFile()) target.delete();
                        }
                        return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, NanoHTTPD.MIME_PLAINTEXT, "OK");
                    } else if (fileName.equals("/upload")) {
                        String path = params.get("path");
                        for (String k : files.keySet()) {
                            if (k.startsWith("files-")) {
                                String fn = params.get(k);
                                String tmpFile = files.get(k);
                                File tmp = new File(tmpFile);
                                File rootFile = getStorageRoot(mContext);
                                File dir = rootFile == null ? null : safeResolve(rootFile, path);
                                File file = dir == null ? null : safeResolve(dir, fn);
                                if (file == null) continue;
                                String root = rootFile.getAbsolutePath();
                                if (file.exists())
                                    file.delete();
                                if (tmp.exists()) {
                                    if (fn.toLowerCase().endsWith(".zip")) {
                                        unzip(tmp, root + "/" + path);
                                    } else {
                                        FileUtils.copyFile(tmp, file);
                                    }
                                }
                                if (tmp.exists())
                                    tmp.delete();
                            }
                        }
                        return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, NanoHTTPD.MIME_PLAINTEXT, "OK");
                    } else if (fileName.equals("/newFolder")) {
                        String path = params.get("path");
                        String name = params.get("name");
                        File rootFile = getStorageRoot(mContext);
                        File dir = rootFile == null ? null : safeResolve(rootFile, path);
                        File file = dir == null ? null : safeResolve(dir, name);
                        if (file == null) {
                            return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, NanoHTTPD.MIME_PLAINTEXT, "非法路径");
                        }
                        if (!file.exists()) {
                            file.mkdirs();
                            File flag = new File(file, ".tvbox_folder");
                            if (!flag.exists())
                                flag.createNewFile();
                        }
                        return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, NanoHTTPD.MIME_PLAINTEXT, "OK");
                    } else if (fileName.equals("/delFolder")) {
                        String path = params.get("path");
                        File rootFile = getStorageRoot(mContext);
                        File file = rootFile == null ? null : safeResolve(rootFile, path);
                        if (file == null) {
                            return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, NanoHTTPD.MIME_PLAINTEXT, "非法路径");
                        }
                        if (file.exists()) {
                            FileUtils.recursiveDelete(file);
                        }
                        return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, NanoHTTPD.MIME_PLAINTEXT, "OK");
                    } else if (fileName.equals("/delFile")) {
                        String path = params.get("path");
                        File rootFile = getStorageRoot(mContext);
                        File file = rootFile == null ? null : safeResolve(rootFile, path);
                        if (file == null) {
                            return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, NanoHTTPD.MIME_PLAINTEXT, "非法路径");
                        }
                        if (file.exists()) {
                            file.delete();
                        }
                        return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, NanoHTTPD.MIME_PLAINTEXT, "OK");
                    }
                } catch (Throwable th) {
                    return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, NanoHTTPD.MIME_PLAINTEXT, "OK");
                }
            }
        }
        //default page: index.html
        return getRequestList.get(0).doResponse(session, "", null, null);
    }

    public static File getTransferDirectory() {
        File dir = new File(Environment.getExternalStorageDirectory(), "TVBox/Transfer");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private static String safeTransferName(String value) {
        if (value == null) return "";
        String name = value.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        name = name.trim();
        if (name.length() == 0 || ".".equals(name) || "..".equals(name)) return "";
        return name.replaceAll("[^a-zA-Z0-9._\\-一-龥() ]", "_");
    }

    private static synchronized File uniqueTransferFile(String name) {
        File directory = getTransferDirectory();
        File target = new File(directory, name);
        if (!target.exists()) return target;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String extension = dot > 0 ? name.substring(dot) : "";
        int index = 1;
        do {
            target = new File(directory, base + " (" + index + ")" + extension);
            index++;
        } while (target.exists());
        return target;
    }

    private Response transferFiles() {
        JsonArray array = new JsonArray();
        File[] files = getTransferDirectory().listFiles();
        if (files != null) {
            Arrays.sort(files, new Comparator<File>() {
                @Override public int compare(File a, File b) { return a.getName().compareToIgnoreCase(b.getName()); }
            });
            for (File file : files) {
                if (!file.isFile()) continue;
                JsonObject item = new JsonObject();
                item.addProperty("name", file.getName());
                item.addProperty("size", file.length());
                item.addProperty("modified", file.lastModified());
                array.add(item);
            }
        }
        return NanoHTTPD.newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", array.toString());
    }

    private boolean isProxyRequest(String fileName, Map<String, String> params) {
        if (params == null) return false;
        if (!params.containsKey("do") && !params.containsKey("go")) return false;
        return fileName.equals("/proxy") || fileName.equals("/");
    }

    private Response handleProxy(IHTTPSession session) {
        Map<String, String> params = session.getParms();
        params.putAll(session.getHeaders());
        if (params.containsKey("do")) {
            boolean isDanmuProxy = "danmu".equals(params.get("do"));
            if (isDanmuProxy) normalizeDanmuParams(params);
            if (isDanmuProxy) LOG.i("echo-proxy-danmu params: " + params.toString());
            Object[] rs = ApiConfig.get().proxyLocal(params);
            return getProxy(rs);
        }
        if (params.containsKey("go")) {
            Object[] rs = Proxy.proxy(params);
            return getProxy(rs);
        }
        return getProxy(null);
    }

    private Response handleAction(Map<String, String> params) {
        if (params == null) return createPlainTextResponse(Response.Status.OK, "ok");
        String action = params.get("do");
        if ("refresh".equals(action)) {
            handleRefreshAction(params);
        }
        return createPlainTextResponse(Response.Status.OK, "ok");
    }

    private void handleRefreshAction(Map<String, String> params) {
        String type = params.get("type");
        if ("danmaku".equals(type)) {
            String path = params.get("path");
            EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_DANMU_REFRESH, path == null ? "" : path));
        }
    }

    private Response handleMedia() {
        try {
            android.app.Activity activity = App.getInstance().getCurrentActivity();
            if (activity == null) return createJSONResponse(Response.Status.OK, "{}");
            final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
            final com.google.gson.JsonObject[] result = new com.google.gson.JsonObject[1];
            result[0] = new com.google.gson.JsonObject();
            final android.app.Activity act = activity;
            new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (act instanceof com.github.tvbox.osc.ui.activity.DetailActivity) {
                            com.github.tvbox.osc.ui.activity.DetailActivity detail = (com.github.tvbox.osc.ui.activity.DetailActivity) act;
                            com.github.tvbox.osc.ui.fragment.PlayFragment playFragment = detail.getPlayFragment();
                            if (playFragment != null) result[0] = playFragment.getMediaInfo();
                        }
                    } catch (Throwable th) {
                        LOG.e("echo-media handleMedia error: " + th.getMessage());
                    } finally {
                        latch.countDown();
                    }
                }
            });
            latch.await(2, java.util.concurrent.TimeUnit.SECONDS);
            return createJSONResponse(Response.Status.OK, result[0].toString());
        } catch (Throwable th) {
            LOG.e("echo-media error: " + th.getMessage());
            return createJSONResponse(Response.Status.OK, "{}");
        }
    }

    private void normalizeDanmuParams(Map<String, String> params) {
        try {
            VodInfo vodInfo = App.getInstance().getVodInfo();
            if (vodInfo == null) return;
            if (!TextUtils.isEmpty(vodInfo.name)) params.put("vodName", vodInfo.name);
            if (!isNumeric(params.get("vodIndex"))) {
                String episode = getCurrentEpisodeIndex(vodInfo);
                if (!TextUtils.isEmpty(episode)) params.put("vodIndex", episode);
            }
        } catch (Throwable th) {
            LOG.e("echo-proxy-danmu normalize error: " + th.getMessage());
        }
    }

    private String getCurrentEpisodeIndex(VodInfo vodInfo) {
        if (vodInfo.seriesMap != null && !TextUtils.isEmpty(vodInfo.playFlag)) {
            java.util.List<VodInfo.VodSeries> series = vodInfo.seriesMap.get(vodInfo.playFlag);
            if (series != null && vodInfo.playIndex >= 0 && vodInfo.playIndex < series.size()) {
                VodInfo.VodSeries current = series.get(vodInfo.playIndex);
                if (current != null && !TextUtils.isEmpty(current.name)) {
                    String number = extractNumber(current.name);
                    return TextUtils.isEmpty(number) ? current.name : number;
                }
            }
        }
        return String.valueOf(Math.max(0, vodInfo.playIndex) + 1);
    }

    private boolean isNumeric(String text) {
        return !TextUtils.isEmpty(text) && text.matches("\\d+");
    }

    private String extractNumber(String text) {
        if (TextUtils.isEmpty(text)) return "";
        Matcher matcher = getPattern("\\d+").matcher(text);
        return matcher.find() ? matcher.group() : "";
    }

    public void setDataReceiver(DataReceiver receiver) {
        mDataReceiver = receiver;
    }

    public DataReceiver getDataReceiver() {
        return mDataReceiver;
    }

    public boolean isStarting() {
        return isStarted;
    }

    public String getServerAddress() {
        String ipAddress = getLocalIPAddress(mContext);
        return "http://" + ipAddress + ":" + RemoteServer.serverPort + "/";
    }

    public String getLoadAddress() {
        return "http://127.0.0.1:" + RemoteServer.serverPort + "/";
    }

    public static Response createPlainTextResponse(Response.IStatus status, String text) {
        return newFixedLengthResponse(status, NanoHTTPD.MIME_PLAINTEXT, text);
    }

    public static Response createJSONResponse(Response.IStatus status, String text) {
        return newFixedLengthResponse(status, "application/json", text);
    }

    @SuppressLint("DefaultLocale")
    public static String getLocalIPAddress(Context context) {
        WifiManager wifiManager = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
        int ipAddress = wifiManager.getConnectionInfo().getIpAddress();
        if (ipAddress == 0) {
            try {
                Enumeration<NetworkInterface> enumerationNi = NetworkInterface.getNetworkInterfaces();
                while (enumerationNi.hasMoreElements()) {
                    NetworkInterface networkInterface = enumerationNi.nextElement();
                    String interfaceName = networkInterface.getDisplayName();
                    if (interfaceName.equals("eth0") || interfaceName.equals("wlan0")) {
                        Enumeration<InetAddress> enumIpAddr = networkInterface.getInetAddresses();
                        while (enumIpAddr.hasMoreElements()) {
                            InetAddress inetAddress = enumIpAddr.nextElement();
                            if (!inetAddress.isLoopbackAddress() && inetAddress instanceof Inet4Address) {
                                return inetAddress.getHostAddress();
                            }
                        }
                    }
                }
            } catch (SocketException e) {
                e.printStackTrace();
            }
        } else {
            return String.format("%d.%d.%d.%d", (ipAddress & 0xff), (ipAddress >> 8 & 0xff), (ipAddress >> 16 & 0xff), (ipAddress >> 24 & 0xff));
        }
        return "0.0.0.0";
    }

    String fileTime(long time, String fmt) {
        Calendar calendar = Calendar.getInstance();
        calendar.setTimeInMillis(time);
        Date date = calendar.getTime();
        SimpleDateFormat sdf = new SimpleDateFormat(fmt);
        return sdf.format(date);
    }

    private static String readText(File file) throws Exception {
        java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.InputStreamReader(new FileInputStream(file), "UTF-8"));
        StringBuilder sb = new StringBuilder();
        try {
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append('\n');
            }
        } finally {
            reader.close();
        }
        return sb.toString();
    }

    /**
     * 校验并解析路径：禁止通过 ../ 跳出存储根目录，避免局域网内任意读写系统文件。
     */
    private static File safeResolve(File root, String path) {
        try {
            String sub = (path == null) ? "" : path;
            File target = new File(root, sub);
            String canonRoot = root.getCanonicalPath();
            String canonTarget = target.getCanonicalPath();
            if (canonTarget.equals(canonRoot) || canonTarget.startsWith(canonRoot + File.separator)) {
                return target;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 返回应用可访问的存储根目录。外部存储不可读时回退到应用专属目录，
     * 保证网页端的本地文件面板至少不会整页卡死。
     */
    /** 是否真正持有存储读取权限 */
    public static boolean hasStoragePermission(Context context) {
        try {
            if (Build.VERSION.SDK_INT < 23) {
                return true;
            }
            return context.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable th) {
            return false;
        }
    }

    /** /log 页面：运行状态 + 存储权限 + 最近崩溃，合并成一份纯文本报告 */
    String runtimeReport(Context context) {
        StringBuilder sb = new StringBuilder();
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
        sb.append("TVBox 自定义版 运行诊断\n");
        sb.append("时间    : ").append(sdf.format(new java.util.Date())).append("\n");
        sb.append("版本    : ").append(com.github.tvbox.osc.BuildConfig.VERSION_NAME)
                .append(" (code ").append(com.github.tvbox.osc.BuildConfig.VERSION_CODE).append(")\n");
        sb.append("包名    : ").append(context.getPackageName()).append("\n");
        sb.append("服务地址: ").append(getServerAddress()).append("\n");
        sb.append("\n");
        sb.append("—— 存储与权限 ——\n");
        try {
            sb.append("系统 API  : ").append(Build.VERSION.SDK_INT).append("\n");
            boolean read = hasStoragePermission(context);
            sb.append("读权限    : ").append(read ? "已授予" : "未授予").append("\n");
            boolean write = true;
            if (Build.VERSION.SDK_INT >= 23) {
                try {
                    write = context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
                } catch (Throwable th) {
                    write = false;
                }
            }
            sb.append("写权限    : ").append(write ? "已授予" : "未授予").append("\n");
            File primary = Environment.getExternalStorageDirectory();
            sb.append("主存储路径: ").append(primary == null ? "null" : primary.getAbsolutePath()).append("\n");
            sb.append("主存储存在: ").append(primary != null && primary.exists() ? "是" : "否").append("\n");
            sb.append("主存储可读: ").append(primary != null && primary.canRead() ? "是" : "否").append("\n");
            int cnt;
            try {
                String[] names = primary == null ? null : primary.list();
                cnt = names == null ? -1 : names.length;
            } catch (Throwable th) {
                cnt = -2;
            }
            sb.append("主存储文件数: ").append(cnt < 0 ? "读取失败(" + cnt + ")" : String.valueOf(cnt)).append("\n");
            File root = getStorageRoot(context);
            sb.append("实际使用目录: ").append(root == null ? "null" : root.getAbsolutePath()).append("\n");
            File appDir = context.getExternalFilesDir(null);
            sb.append("App私有目录 : ").append(appDir == null ? "null" : appDir.getAbsolutePath()).append("\n");
            File[] kids = root == null ? null : root.listFiles();
            sb.append("该目录文件数: ").append(kids == null ? "读取失败" : String.valueOf(kids.length)).append("\n");
            sb.append("结论      : ");
            if (root == null) {
                sb.append("找不到可用的存储目录").append("\n");
            } else if (!read) {
                sb.append("系统判定未授予存储权限").append("\n");
            } else if (kids == null) {
                sb.append("目录存在但无法列出，可能被系统限制").append("\n");
            } else if (kids.length == 0) {
                sb.append("目录为空（权限正常，只是没有文件）").append("\n");
            } else {
                sb.append("正常").append("\n");
            }
        } catch (Throwable th) {
            sb.append("状态采集失败: ").append(th.toString()).append("\n");
        }
        sb.append("\n");
        sb.append("—— 最近崩溃 ——\n");
        try {
            File logFile = com.github.tvbox.osc.util.CrashHandler.latestLog();
            if (logFile == null || !logFile.exists()) {
                sb.append("暂无崩溃日志\n");
            } else {
                sb.append(readText(logFile));
            }
        } catch (Throwable th) {
            sb.append("读取崩溃日志失败: ").append(th.getMessage()).append("\n");
        }
        return sb.toString();
    }

    /** 存储与权限的真实状态，供 /diag 与排查使用 */
    static String diagJson(Context context) {
        JsonObject o = new JsonObject();
        try {
            o.addProperty("sdk", Build.VERSION.SDK_INT);
            o.addProperty("readGranted", hasStoragePermission(context));
            boolean writeGranted = false;
            try {
                writeGranted = context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
            } catch (Throwable ignored) {
            }
            o.addProperty("writeGranted", writeGranted);
            File primary = Environment.getExternalStorageDirectory();
            o.addProperty("primaryPath", primary == null ? "null" : primary.getAbsolutePath());
            boolean exists = primary != null && primary.exists();
            o.addProperty("primaryExists", exists);
            boolean canRead = primary != null && primary.canRead();
            o.addProperty("primaryCanRead", canRead);
            int count = -1;
            try {
                String[] names = primary == null ? null : primary.list();
                count = names == null ? -2 : names.length;
            } catch (Throwable th) {
                count = -3;
            }
            o.addProperty("primaryListCount", count);
            File root = getStorageRoot(context);
            o.addProperty("resolvedRoot", root == null ? "null" : root.getAbsolutePath());
            File appDir = context.getExternalFilesDir(null);
            o.addProperty("appDir", appDir == null ? "null" : appDir.getAbsolutePath());
            o.addProperty("appDirExists", appDir != null && appDir.exists());
        } catch (Throwable th) {
            o.addProperty("diagError", th.toString());
        }
        return o.toString();
    }

    public static File getStorageRoot(Context context) {
        try {
            File primary = Environment.getExternalStorageDirectory();
            if (primary != null && primary.exists() && primary.listFiles() != null) {
                return primary;
            }
        } catch (Throwable ignored) {
        }
        try {
            File fallback = context.getExternalFilesDir(null);
            if (fallback != null && fallback.exists()) return fallback;
        } catch (Throwable ignored) {
        }
        return null;
    }

    private String safeServerAddress() {
        try {
            return getServerAddress().replace("http://", "clan://");
        } catch (Throwable th) {
            return "clan://localhost/";
        }
    }

    /** 统一用 JSON 报告错误，前端可以解析并正常关闭加载遮罩 */
    private Response storageErrorResponse(String message) {
        JsonObject info = new JsonObject();
        info.addProperty("remote", safeServerAddress());
        info.addProperty("del", 0);
        info.addProperty("parent", ".");
        info.add("files", new JsonArray());
        info.addProperty("error", message == null ? "" : message);
        return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, "application/json; charset=utf-8", info.toString());
    }

    private Response serveLocalFile(Context context, String path) {
        File root = getStorageRoot(context);
        if (root == null) {
            return storageErrorResponse("无法定位存储目录（系统未授予存储权限，或存储不可用）。可打开 /diag 查看详细状态");
        }
        if (!hasStoragePermission(context)) {
            return storageErrorResponse("系统判定未授予存储权限，请在系统设置中允许后重试。可打开 /diag 查看详细状态");
        }
        File target = (path == null || path.isEmpty()) ? root : safeResolve(root, path);
        if (target == null) {
            return storageErrorResponse("路径非法");
        }
        if (!target.exists()) {
            return storageErrorResponse(path == null || path.isEmpty() ? "存储目录不可读" : "目录不存在：" + path);
        }
        if (target.isFile()) {
            try {
                return NanoHTTPD.newChunkedResponse(NanoHTTPD.Response.Status.OK, "application/octet-stream", new FileInputStream(target));
            } catch (Throwable th) {
                return storageErrorResponse("文件读取失败：" + (th.getMessage() == null ? th.toString() : th.getMessage()));
            }
        }
        if (!target.canRead()) {
            return storageErrorResponse("没有读取存储的权限，请在系统设置中允许后重试");
        }
        try {
            return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, "application/json; charset=utf-8",
                    fileList(root.getAbsolutePath(), path == null ? "" : path));
        } catch (Throwable th) {
            return storageErrorResponse("读取目录失败：" + (th.getMessage() == null ? th.toString() : th.getMessage()));
        }
    }

    String fileList(String root, String path) {
        File file = new File(root + "/" + path);
        File[] list = file.listFiles();
        JsonObject info = new JsonObject();
        info.addProperty("root", root);
        info.addProperty("remote", safeServerAddress());
        info.addProperty("del", 0);
        if (path.isEmpty()) {
            info.addProperty("parent", ".");
        } else {
            info.addProperty("parent", file.getParentFile().getAbsolutePath().replace(root + "/", "").replace(root, ""));
        }
        if (list == null || list.length == 0) {
            info.add("files", new JsonArray());
            return info.toString();
        }
        Arrays.sort(list, new Comparator<File>() {
            @Override
            public int compare(File o1, File o2) {
                if (o1.isDirectory() && o2.isFile()) return -1;
                return o1.isFile() && o2.isDirectory() ? 1 : o1.getName().compareTo(o2.getName());
            }
        });
        JsonArray result = new JsonArray();
        for (File f : list) {
            if (f.getName().startsWith(".")) {
                if (f.getName().equals(".tvbox_folder")) {
                    info.addProperty("del", 1);
                }
                continue;
            }
            JsonObject fileObj = new JsonObject();
            fileObj.addProperty("name", f.getName());
            fileObj.addProperty("path", f.getAbsolutePath().replace(root + "/", ""));
            fileObj.addProperty("time", fileTime(f.lastModified(), "yyyy/MM/dd aHH:mm:ss"));
            fileObj.addProperty("dir", f.isDirectory() ? 1 : 0);
            result.add(fileObj);
        }
        info.add("files", result);
        return info.toString();
    }

    void unzip(File zipFilePath, String destDirectory) throws Throwable {
        File destDir = new File(destDirectory);
        if (!destDir.exists()) {
            destDir.mkdirs();
        }
        ZipFile zip = new ZipFile(zipFilePath);
        Enumeration<ZipEntry> iter = (Enumeration<ZipEntry>) zip.entries();
        while (iter.hasMoreElements()) {
            ZipEntry entry = iter.nextElement();
            InputStream is = zip.getInputStream(entry);
            String filePath = destDirectory + File.separator + entry.getName();
            if (!entry.isDirectory()) {
                extractFile(is, filePath);
            } else {
                File dir = new File(filePath);
                if (!dir.exists())
                    dir.mkdirs();
                File flag = new File(dir + "/.tvbox_folder");
                if (!flag.exists())
                    flag.createNewFile();
            }
        }
    }

    void extractFile(InputStream inputStream, String destFilePath) throws Throwable {
        File dst = new File(destFilePath);
        if (dst.exists())
            dst.delete();
        BufferedOutputStream bos = new BufferedOutputStream(new FileOutputStream(destFilePath));
        byte[] bytesIn = new byte[2048];
        int len = inputStream.read(bytesIn);
        while (len > 0) {
            bos.write(bytesIn, 0, len);
            len = inputStream.read(bytesIn);
        }
        bos.close();
    }

}
