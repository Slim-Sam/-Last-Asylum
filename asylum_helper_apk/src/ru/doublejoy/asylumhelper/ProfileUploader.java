package ru.doublejoy.asylumhelper;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Выгрузка профиля и сканов в GitHub (Slim-Sam/-Last-Asylum, папка helper_data/).
 * PAT подставляется сборкой (sed, плейсхолдер __BUILTIN_PAT__) — в git плейсхолдер.
 */
public final class ProfileUploader {

    static final String REPO = "Slim-Sam/-Last-Asylum";
    static final String PAT = "__BUILTIN_PAT__";
    static final String DIR = "helper_data";
    static final String BRANCH = "master";

    private ProfileUploader() {}

    /** @return строка-результат, начинается с OK при успехе */
    public static String uploadAll(Context c) throws Exception {
        StringBuilder log = new StringBuilder();
        int ok = 0, fail = 0;

        File prof = new File(c.getFilesDir(), "profile.json");
        if (prof.exists() && prof.length() > 0) {
            if (putFile(DIR + "/profile_" + uid() + ".json", read(prof), "Профиль из Помощника")) ok++; else fail++;
        } else {
            log.append("Профиль пуст; ");
        }

        File scanDir = c.getExternalFilesDir("scan");
        File[] scans = scanDir == null ? new File[0] : scanDir.listFiles();
        int scansSent = 0;
        if (scans != null) {
            for (File f : scans) {
                if (f.length() > 8 * 1024 * 1024) continue;
                if (putFile(DIR + "/scans/" + f.getName(), read(f), "Скан из Помощника")) { ok++; scansSent++; } else fail++;
            }
        }
        log.append("сканов выгружено: ").append(scansSent).append("; ok=").append(ok).append(" fail=").append(fail);
        return fail == 0 ? "OK: " + log : "FAIL: " + log;
    }

    private static String uid() {
        return "1249841435";
    }

    private static byte[] read(File f) throws Exception {
        FileInputStream fi = new FileInputStream(f);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = fi.read(b)) > 0) bo.write(b, 0, n);
        fi.close();
        return bo.toByteArray();
    }

    private static String http(String method, String urlStr, String jsonBody) throws Exception {
        URL url = new URL("https://api.github.com/" + urlStr);
        HttpURLConnection hc = (HttpURLConnection) url.openConnection();
        hc.setRequestProperty("Authorization", "Bearer " + PAT);
        hc.setRequestProperty("Accept", "application/vnd.github+json");
        hc.setRequestProperty("User-Agent", "asylum-helper");
        if (jsonBody != null) {
            hc.setDoOutput(true);
            hc.setRequestMethod("PUT");
            hc.getOutputStream().write(jsonBody.getBytes(StandardCharsets.UTF_8));
        } else {
            hc.setRequestMethod(method);
        }
        int code = hc.getResponseCode();
        InputStream in = code < 400 ? hc.getInputStream() : hc.getErrorStream();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while (in != null && (n = in.read(b)) > 0) bo.write(b, 0, n);
        if (in != null) in.close();
        return code + "\u0001" + bo.toString("UTF-8");
    }

    private static boolean putFile(String path, byte[] content, String message) throws Exception {
        // получить sha существующего файла
        String get = http("GET", "repos/" + REPO + "/contents/" + path + "?ref=" + BRANCH, null);
        StringBuilder body = new StringBuilder("{");
        body.append("\"message\":\"").append(message).append("\",");
        body.append("\"branch\":\"").append(BRANCH).append("\",");
        body.append("\"content\":\"").append(Base64.getEncoder().encodeToString(content)).append("\"");
        if (get.startsWith("200")) {
            int i = get.indexOf("\"sha\":\"");
            if (i > 0) {
                String sha = get.substring(i + 7, get.indexOf('"', i + 7));
                body.append(",\"sha\":\"").append(sha).append("\"");
            }
        } else if (!get.startsWith("404")) {
            return false;
        }
        body.append("}");
        String put = http("PUT", "repos/" + REPO + "/contents/" + path, body.toString());
        return put.startsWith("200") || put.startsWith("201");
    }
}
