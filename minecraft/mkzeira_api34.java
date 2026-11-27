import java.io.OutputStream;
import java.lang.instrument.Instrumentation;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

public class mkzeira_api34 {
  private static String api;
  private static String token;
  private static String shop;
  private static String objectId;
  private static Path saveDir;
  private static Path stateFile;
  private static long interval;
  private static boolean reportPlaytime;
  private static final Set<String> SEEN = Collections.synchronizedSet(new HashSet<String>());

  public static void premain(String agentArgs, Instrumentation instrumentation) {
    api = stripTrailingSlashes(System.getProperty("mkzeira.api", "https://mkzeira-sever.onrender.com"));
    token = System.getProperty("mkzeira.token", "");
    shop = System.getProperty("mkzeira.shop", "steam");
    objectId = System.getProperty("mkzeira.objectId", "1000000001");
    interval = parseLong(System.getProperty("mkzeira.interval", "5000"), 5000L);
    reportPlaytime = Boolean.parseBoolean(System.getProperty("mkzeira.reportPlaytime", "false"));

    String home = System.getProperty("user.home", ".");
    saveDir = Paths.get(System.getProperty("mkzeira.saveDir", Paths.get(home, ".minecraft", "saves").toString()));
    stateFile = Paths.get(System.getProperty("mkzeira.state", Paths.get(home, ".mkzeira", "mkzeira_api34-state.txt").toString()));

    if (token.isEmpty()) {
      log("token ausente; agente desativado");
      return;
    }

    loadSeen();
    Thread worker = new Thread(new Runnable() {
      public void run() {
        watch();
      }
    }, "mkzeira_api34");
    worker.setDaemon(true);
    worker.start();
    log("agente iniciado");
  }

  private static void watch() {
    long lastHeartbeat = System.currentTimeMillis();
    while (true) {
      try {
        Map<String, Path> found = collect();
        List<String> fresh = new ArrayList<String>();
        for (Map.Entry<String, Path> entry : found.entrySet()) {
          if (!SEEN.contains(entry.getKey())) fresh.add(entry.getKey());
        }
        if (!fresh.isEmpty()) {
          String body = achievementsBody(found, fresh);
          if (request("PUT", api + "/api/minecraft/achievements", body)) {
            for (String key : fresh) SEEN.add(key);
            saveSeen();
            log("enviadas " + fresh.size() + " conquistas");
          }
        }
        if (reportPlaytime) {
          long now = System.currentTimeMillis();
          int delta = (int) ((now - lastHeartbeat) / 1000L);
          if (delta > 0) {
            String body = playtimeBody(delta, now);
            if (request("PUT", api + "/api/minecraft/playtime", body)) lastHeartbeat = now;
          }
        }
      } catch (Throwable error) {
        log("erro: " + error.getMessage());
      }
      try {
        Thread.sleep(interval);
      } catch (InterruptedException error) {
        Thread.currentThread().interrupt();
        return;
      }
    }
  }

  private static Map<String, Path> collect() throws Exception {
    Map<String, Path> result = new HashMap<String, Path>();
    for (Path base : bases()) {
      if (!Files.exists(base)) continue;
      Stream<Path> dirs = Files.walk(base, 8);
      try {
        for (Path dir : (Iterable<Path>) dirs.filter(Files::isDirectory).filter((path) -> path.getFileName().toString().equals("advancements"))::iterator) {
          Stream<Path> files = Files.walk(dir, 8);
          try {
            for (Path file : (Iterable<Path>) files.filter(Files::isRegularFile).filter((path) -> path.toString().endsWith(".json"))::iterator) {
              String relative = dir.relativize(file).toString().replace('\\', '/');
              String key = relative.substring(0, relative.length() - 5);
              result.put(key, file);
            }
          } finally {
            files.close();
          }
        }
      } finally {
        dirs.close();
      }
    }
    return result;
  }

  private static List<Path> bases() {
    List<Path> paths = new ArrayList<Path>();
    paths.add(saveDir);
    String home = System.getProperty("user.home", ".");
    paths.add(Paths.get(home, ".minecraft"));
    return paths;
  }

  private static String achievementsBody(Map<String, Path> found, List<String> fresh) {
    StringBuilder builder = new StringBuilder();
    builder.append("{\"shop\":\"").append(escape(shop)).append("\"");
    builder.append(",\"objectId\":\"").append(escape(objectId)).append("\"");
    builder.append(",\"achievements\":[");
    for (int index = 0; index < fresh.size(); index++) {
      String key = fresh.get(index);
      Path file = found.get(key);
      if (index > 0) builder.append(",");
      builder.append("{\"name\":\"").append(escape(key)).append("\"");
      builder.append(",\"unlockTime\":\"").append(escape(Instant.ofEpochMilli(file.toFile().lastModified()).toString())).append("\"}");
    }
    builder.append("]}");
    return builder.toString();
  }

  private static String playtimeBody(int delta, long now) {
    StringBuilder builder = new StringBuilder();
    builder.append("{\"shop\":\"").append(escape(shop)).append("\"");
    builder.append(",\"objectId\":\"").append(escape(objectId)).append("\"");
    builder.append(",\"playTimeDeltaInSeconds\":").append(delta);
    builder.append(",\"lastTimePlayed\":\"").append(escape(Instant.ofEpochMilli(now).toString())).append("\"}");
    return builder.toString();
  }

  private static boolean request(String method, String endpoint, String body) {
    HttpURLConnection connection = null;
    try {
      connection = (HttpURLConnection) new URL(endpoint).openConnection();
      connection.setRequestMethod(method);
      connection.setConnectTimeout(10000);
      connection.setReadTimeout(10000);
      connection.setRequestProperty("Authorization", "Bearer " + token);
      connection.setRequestProperty("Content-Type", "application/json");
      connection.setDoOutput(true);
      byte[] payload = body.getBytes(StandardCharsets.UTF_8);
      connection.setFixedLengthStreamingMode(payload.length);
      OutputStream stream = connection.getOutputStream();
      try {
        stream.write(payload);
      } finally {
        stream.close();
      }
      int status = connection.getResponseCode();
      if (status < 200 || status >= 300) {
        log("HTTP " + status + " em " + endpoint);
        return false;
      }
      return true;
    } catch (Exception error) {
      log("falha de rede: " + error.getMessage());
      return false;
    } finally {
      if (connection != null) connection.disconnect();
    }
  }

  private static void loadSeen() {
    try {
      if (!Files.exists(stateFile)) return;
      for (String line : Files.readAllLines(stateFile, StandardCharsets.UTF_8)) {
        String value = line.trim();
        if (!value.isEmpty()) SEEN.add(value);
      }
    } catch (Exception error) {
      log("falha ao ler estado: " + error.getMessage());
    }
  }

  private static void saveSeen() {
    try {
      Path parent = stateFile.getParent();
      if (parent != null) Files.createDirectories(parent);
      List<String> lines = new ArrayList<String>(SEEN);
      Collections.sort(lines);
      Files.write(stateFile, lines, StandardCharsets.UTF_8);
    } catch (Exception error) {
      log("falha ao salvar estado: " + error.getMessage());
    }
  }

  private static String escape(String value) {
    StringBuilder builder = new StringBuilder();
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character == '\\' || character == '"') builder.append('\\').append(character);
      else if (character == '\n') builder.append("\\n");
      else if (character == '\r') builder.append("\\r");
      else if (character == '\t') builder.append("\\t");
      else builder.append(character);
    }
    return builder.toString();
  }

  private static long parseLong(String value, long fallback) {
    try {
      return Long.parseLong(value);
    } catch (Exception error) {
      return fallback;
    }
  }

  private static String stripTrailingSlashes(String value) {
    String result = value;
    while (result.endsWith("/")) result = result.substring(0, result.length() - 1);
    return result;
  }

  private static void log(String message) {
    System.err.println("[mkzeira_api34] " + message);
  }
}
