package com.rail.service;

import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 免 Key 全球 Terrarium DEM 高程瓦片读取与本地持久化缓存客户端
 * 解码公式：elev(m) = (R * 256 + G + B / 256.0) - 32768.0
 */
@Component
public class DemTileClient {

    private static final String TILE_URL = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/%d/%d/%d.png";
    private final Path cacheRoot;
    private final HttpClient httpClient;
    private final ExecutorService fetchPool = Executors.newFixedThreadPool(6);
    private final Map<String, float[]> memoryTiles = new ConcurrentHashMap<>();

    public DemTileClient() {
        this.cacheRoot = Files.isDirectory(Path.of("data"))
                ? Path.of("data", "dem_cache")
                : Path.of("backend", "data", "dem_cache");
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(6))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    /**
     * 批量预热给定采样点所需的全部瓦片（并发拉取缺失瓦片并落盘）
     */
    public boolean prefetchTiles(int z, Set<TileKey> keys) {
        List<CompletableFuture<Boolean>> futures = new ArrayList<>();
        for (TileKey k : keys) {
            String id = k.id();
            if (memoryTiles.containsKey(id)) continue;
            futures.add(CompletableFuture.supplyAsync(() -> loadTile(k) != null, fetchPool));
        }
        boolean anyOk = !memoryTiles.isEmpty();
        for (CompletableFuture<Boolean> f : futures) {
            try {
                if (Boolean.TRUE.equals(f.join())) anyOk = true;
            } catch (Exception ignored) {
            }
        }
        return anyOk;
    }

    /**
     * 对单个经纬度执行双线性插值海拔采样（单位：米）
     */
    public double sampleElevation(int z, double lon, double lat) {
        double n = 1 << z;
        double xFloat = ((lon + 180.0) / 360.0) * n;
        double latRad = Math.toRadians(Math.max(-85.05, Math.min(85.05, lat)));
        double yFloat = (1.0 - Math.log(Math.tan(latRad) + 1.0 / Math.cos(latRad)) / Math.PI) / 2.0 * n;

        int tx = Math.max(0, Math.min((int) n - 1, (int) Math.floor(xFloat)));
        int ty = Math.max(0, Math.min((int) n - 1, (int) Math.floor(yFloat)));
        float[] grid = loadTile(new TileKey(z, tx, ty));
        if (grid == null) return Double.NaN;

        double px = (xFloat - tx) * 256.0 - 0.5;
        double py = (yFloat - ty) * 256.0 - 0.5;
        int x0 = Math.max(0, Math.min(255, (int) Math.floor(px)));
        int y0 = Math.max(0, Math.min(255, (int) Math.floor(py)));
        int x1 = Math.min(255, x0 + 1);
        int y1 = Math.min(255, y0 + 1);
        double fx = Math.max(0.0, Math.min(1.0, px - x0));
        double fy = Math.max(0.0, Math.min(1.0, py - y0));

        double v00 = grid[y0 * 256 + x0];
        double v10 = grid[y0 * 256 + x1];
        double v01 = grid[y1 * 256 + x0];
        double v11 = grid[y1 * 256 + x1];
        double top = v00 * (1 - fx) + v10 * fx;
        double bot = v01 * (1 - fx) + v11 * fx;
        return top * (1 - fy) + bot * fy;
    }

    public static TileKey toTileKey(int z, double lon, double lat) {
        int n = 1 << z;
        int tx = Math.max(0, Math.min(n - 1, (int) Math.floor(((lon + 180.0) / 360.0) * n)));
        double latRad = Math.toRadians(Math.max(-85.05, Math.min(85.05, lat)));
        int ty = Math.max(0, Math.min(n - 1,
                (int) Math.floor((1.0 - Math.log(Math.tan(latRad) + 1.0 / Math.cos(latRad)) / Math.PI) / 2.0 * n)));
        return new TileKey(z, tx, ty);
    }

    private float[] loadTile(TileKey key) {
        String id = key.id();
        float[] cached = memoryTiles.get(id);
        if (cached != null) return cached;

        Path file = cacheRoot.resolve(String.valueOf(key.z))
                .resolve(String.valueOf(key.x))
                .resolve(key.y + ".png");
        try {
            BufferedImage img = null;
            if (Files.isRegularFile(file) && Files.size(file) > 100) {
                try (InputStream in = Files.newInputStream(file)) {
                    img = ImageIO.read(in);
                }
            }
            if (img == null) {
                String url = String.format(TILE_URL, key.z, key.x, key.y);
                HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofSeconds(8))
                        .header("User-Agent", "ChinaRailViz/1.0")
                        .GET()
                        .build();
                HttpResponse<byte[]> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofByteArray());
                if (resp.statusCode() == 200 && resp.body().length > 100) {
                    Files.createDirectories(file.getParent());
                    Files.write(file, resp.body(), StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
                    img = ImageIO.read(new ByteArrayInputStream(resp.body()));
                }
            }
            if (img != null && img.getWidth() >= 256 && img.getHeight() >= 256) {
                float[] grid = new float[256 * 256];
                for (int y = 0; y < 256; y++) {
                    for (int x = 0; x < 256; x++) {
                        int argb = img.getRGB(x, y);
                        int r = (argb >> 16) & 0xFF;
                        int g = (argb >> 8) & 0xFF;
                        int b = argb & 0xFF;
                        float elev = (float) ((r * 256.0 + g + b / 256.0) - 32768.0);
                        grid[y * 256 + x] = Math.max(-450f, Math.min(8900f, elev));
                    }
                }
                if (memoryTiles.size() > 240) {
                    memoryTiles.clear();
                }
                memoryTiles.put(id, grid);
                return grid;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    public record TileKey(int z, int x, int y) {
        public String id() {
            return z + "/" + x + "/" + y;
        }
    }
}
