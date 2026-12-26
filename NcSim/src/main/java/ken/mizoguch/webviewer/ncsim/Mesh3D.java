package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Immutable 3D triangle mesh supporting primitive creation, ASCII/Binary STL and OBJ parsing,
 * placement transforms, vertical ray intersection, collision checks, and ASCII STL export.
 *
 * @author mizoguch-ken
 */
public final class Mesh3D {

    public enum Role {
        STOCK,
        TARGET,
        FIXTURE
    }

    public static final int MAX_TRIANGLES = 500_000;

    private final String name_;
    private final Role role_;
    private final String colorHex_;
    private final double[] vertices_;
    private final int[] indices_;
    private final double[] bounds_; // [minX, minY, minZ, maxX, maxY, maxZ]

    public Mesh3D(String name, Role role, String colorHex, double[] vertices, int[] indices) {
        if ((vertices == null) || (vertices.length % 3 != 0) || (vertices.length == 0)) {
            throw new IllegalArgumentException("Mesh vertices must be a non-empty multiple of 3");
        }
        if ((indices == null) || (indices.length % 3 != 0) || (indices.length == 0)) {
            throw new IllegalArgumentException("Mesh indices must be a non-empty multiple of 3");
        }
        int triCount = indices.length / 3;
        if (triCount > MAX_TRIANGLES) {
            throw new IllegalArgumentException("Triangle count exceeds maximum (" + MAX_TRIANGLES + ")");
        }
        name_ = ((name != null) && !name.isBlank()) ? name.trim() : "mesh";
        role_ = (role != null) ? role : Role.TARGET;
        colorHex_ = ((colorHex != null) && !colorHex.isBlank()) ? colorHex.trim() : defaultColorForRole(role_);
        vertices_ = Arrays.copyOf(vertices, vertices.length);
        indices_ = Arrays.copyOf(indices, indices.length);
        bounds_ = computeBounds(vertices_);
    }

    private static String defaultColorForRole(Role role) {
        return switch (role) {
            case STOCK -> "#64748b";
            case TARGET -> "#22c55e";
            case FIXTURE -> "#f59e0b";
        };
    }

    private static double[] computeBounds(double[] v) {
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY, minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < v.length; i += 3) {
            double x = v[i], y = v[i + 1], z = v[i + 2];
            if (x < minX) minX = x;
            if (y < minY) minY = y;
            if (z < minZ) minZ = z;
            if (x > maxX) maxX = x;
            if (y > maxY) maxY = y;
            if (z > maxZ) maxZ = z;
        }
        return new double[]{minX, minY, minZ, maxX, maxY, maxZ};
    }

    public String name() {
        return name_;
    }

    public Role role() {
        return role_;
    }

    public String colorHex() {
        return colorHex_;
    }

    public int vertexCount() {
        return vertices_.length / 3;
    }

    public int triangleCount() {
        return indices_.length / 3;
    }

    public double[] vertices() {
        return vertices_;
    }

    public int[] indices() {
        return indices_;
    }

    public double minX() { return bounds_[0]; }
    public double minY() { return bounds_[1]; }
    public double minZ() { return bounds_[2]; }
    public double maxX() { return bounds_[3]; }
    public double maxY() { return bounds_[4]; }
    public double maxZ() { return bounds_[5]; }

    public Mesh3D withRoleAndColor(Role role, String colorHex) {
        return new Mesh3D(name_, role, colorHex, vertices_, indices_);
    }

    public static Mesh3D createBox(String name, Role role, double widthX, double depthY, double heightZ, String color) {
        if ((widthX <= 0.0d) || (depthY <= 0.0d) || (heightZ <= 0.0d)
                || !Double.isFinite(widthX) || !Double.isFinite(depthY) || !Double.isFinite(heightZ)) {
            throw new IllegalArgumentException("Box dimensions must be positive");
        }
        double hx = widthX * 0.5d;
        double hy = depthY * 0.5d;
        double hz = heightZ * 0.5d;
        double[] verts = {
            -hx, -hy, -hz,
             hx, -hy, -hz,
             hx,  hy, -hz,
            -hx,  hy, -hz,
            -hx, -hy,  hz,
             hx, -hy,  hz,
             hx,  hy,  hz,
            -hx,  hy,  hz
        };
        int[] idx = {
            0, 2, 1, 0, 3, 2, // bottom (-Z)
            4, 5, 6, 4, 6, 7, // top (+Z)
            0, 1, 5, 0, 5, 4, // front (-Y)
            2, 3, 7, 2, 7, 6, // back (+Y)
            0, 4, 7, 0, 7, 3, // left (-X)
            1, 2, 6, 1, 6, 5  // right (+X)
        };
        return new Mesh3D(name, role, color, verts, idx);
    }

    public static Mesh3D createCylinder(String name, Role role, double diameter, double height,
            int radialSegments, String axis, String color) {
        if ((diameter <= 0.0d) || (height <= 0.0d) || !Double.isFinite(diameter) || !Double.isFinite(height)) {
            throw new IllegalArgumentException("Cylinder diameter and height must be positive");
        }
        int segs = Math.max(8, Math.min(128, radialSegments));
        double r = diameter * 0.5d;
        double hh = height * 0.5d;
        String ax = (axis != null) ? axis.trim().toUpperCase(Locale.ROOT) : "Z";

        int vertCount = segs * 2 + 2;
        double[] verts = new double[vertCount * 3];
        // Bottom center at idx 0, Top center at idx 1
        setCylinderPoint(verts, 0, ax, 0.0d, 0.0d, -hh);
        setCylinderPoint(verts, 1, ax, 0.0d, 0.0d, hh);
        for (int i = 0; i < segs; i++) {
            double ang = (2.0d * Math.PI * i) / segs;
            double c = r * Math.cos(ang);
            double s = r * Math.sin(ang);
            setCylinderPoint(verts, 2 + i, ax, c, s, -hh);
            setCylinderPoint(verts, 2 + segs + i, ax, c, s, hh);
        }

        int[] idx = new int[segs * 4 * 3];
        int p = 0;
        for (int i = 0; i < segs; i++) {
            int next = (i + 1) % segs;
            int b0 = 2 + i;
            int b1 = 2 + next;
            int t0 = 2 + segs + i;
            int t1 = 2 + segs + next;
            // bottom cap
            idx[p++] = 0; idx[p++] = b1; idx[p++] = b0;
            // top cap
            idx[p++] = 1; idx[p++] = t0; idx[p++] = t1;
            // side quad
            idx[p++] = b0; idx[p++] = b1; idx[p++] = t1;
            idx[p++] = b0; idx[p++] = t1; idx[p++] = t0;
        }
        return new Mesh3D(name, role, color, verts, idx);
    }

    private static void setCylinderPoint(double[] verts, int vIdx, String axis, double u, double v, double h) {
        int base = vIdx * 3;
        switch (axis) {
            case "X" -> { verts[base] = h; verts[base + 1] = u; verts[base + 2] = v; }
            case "Y" -> { verts[base] = u; verts[base + 1] = h; verts[base + 2] = v; }
            default -> { verts[base] = u; verts[base + 1] = v; verts[base + 2] = h; }
        }
    }

    public static Mesh3D parseStl(String name, Role role, byte[] data, String color) {
        if ((data == null) || (data.length < 15)) {
            throw new IllegalArgumentException("STL data is empty or too short");
        }
        if (looksLikeAsciiStl(data)) {
            return parseAsciiStl(name, role, new String(data, StandardCharsets.UTF_8), color);
        }
        return parseBinaryStl(name, role, data, color);
    }

    private static boolean looksLikeAsciiStl(byte[] data) {
        int checkLen = Math.min(data.length, 512);
        String head = new String(data, 0, checkLen, StandardCharsets.US_ASCII).trim().toLowerCase(Locale.ROOT);
        if (!head.startsWith("solid")) {
            return false;
        }
        if (data.length >= 84) {
            int triCount = ByteBuffer.wrap(data, 80, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
            long expectedBinaryLen = 84L + (long) triCount * 50L;
            if ((triCount > 0) && (expectedBinaryLen == data.length)) {
                return false;
            }
        }
        String sample = new String(data, 0, Math.min(data.length, 2048), StandardCharsets.US_ASCII)
                .toLowerCase(Locale.ROOT);
        return sample.contains("facet") && sample.contains("vertex");
    }

    private static Mesh3D parseBinaryStl(String name, Role role, byte[] data, String color) {
        if (data.length < 84) {
            throw new IllegalArgumentException("Invalid binary STL header");
        }
        ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        buf.position(80);
        long triCountLong = Integer.toUnsignedLong(buf.getInt());
        if ((triCountLong <= 0) || (triCountLong > MAX_TRIANGLES)) {
            throw new IllegalArgumentException("Invalid STL triangle count: " + triCountLong);
        }
        int triCount = (int) triCountLong;
        if (data.length < 84L + triCountLong * 50L) {
            throw new IllegalArgumentException("Truncated binary STL data");
        }
        double[] verts = new double[triCount * 9];
        int[] idx = new int[triCount * 3];
        for (int t = 0; t < triCount; t++) {
            // Skip normal (12 bytes)
            buf.getFloat();
            buf.getFloat();
            buf.getFloat();
            for (int k = 0; k < 3; k++) {
                int vBase = (t * 3 + k) * 3;
                verts[vBase] = buf.getFloat();
                verts[vBase + 1] = buf.getFloat();
                verts[vBase + 2] = buf.getFloat();
                idx[t * 3 + k] = t * 3 + k;
            }
            buf.getShort(); // attribute byte count
        }
        return new Mesh3D(name, role, color, verts, idx);
    }

    private static double parseFiniteDouble(String raw, String label) {
        double value;
        try {
            value = Double.parseDouble(raw);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid " + label + ": " + raw, ex);
        }
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("Non-finite " + label + ": " + raw);
        }
        return value;
    }

    private static int parseFaceIndex(String raw) {
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid OBJ vertex index: " + raw, ex);
        }
    }

    private static Mesh3D parseAsciiStl(String name, Role role, String text, String color) {
        List<Double> vertsList = new ArrayList<>();
        String[] lines = text.split("\\r?\\n");
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.regionMatches(true, 0, "vertex", 0, 6)
                    && (trimmed.length() > 6) && Character.isWhitespace(trimmed.charAt(6))) {
                String[] parts = trimmed.substring(6).trim().split("\\s+");
                if (parts.length >= 3) {
                    vertsList.add(parseFiniteDouble(parts[0], "STL vertex X"));
                    vertsList.add(parseFiniteDouble(parts[1], "STL vertex Y"));
                    vertsList.add(parseFiniteDouble(parts[2], "STL vertex Z"));
                    if ((vertsList.size() / 9) > MAX_TRIANGLES) {
                        throw new IllegalArgumentException("STL triangle count exceeds maximum (" + MAX_TRIANGLES + ")");
                    }
                }
            }
        }
        int vertCount = vertsList.size() / 3;
        int triCount = vertCount / 3;
        if (triCount == 0) {
            throw new IllegalArgumentException("No triangles found in ASCII STL");
        }
        double[] verts = new double[triCount * 9];
        int[] idx = new int[triCount * 3];
        for (int i = 0; i < triCount * 9; i++) {
            verts[i] = vertsList.get(i);
        }
        for (int i = 0; i < triCount * 3; i++) {
            idx[i] = i;
        }
        return new Mesh3D(name, role, color, verts, idx);
    }

    public static Mesh3D parseObj(String name, Role role, String text, String color) {
        if ((text == null) || text.isBlank()) {
            throw new IllegalArgumentException("OBJ data is empty");
        }
        List<Double> vertsList = new ArrayList<>();
        List<Integer> idxList = new ArrayList<>();
        String[] lines = text.split("\\r?\\n");
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            if (trimmed.startsWith("v ") || trimmed.startsWith("v\t")) {
                String[] parts = trimmed.substring(1).trim().split("\\s+");
                if (parts.length >= 3) {
                    vertsList.add(parseFiniteDouble(parts[0], "OBJ vertex X"));
                    vertsList.add(parseFiniteDouble(parts[1], "OBJ vertex Y"));
                    vertsList.add(parseFiniteDouble(parts[2], "OBJ vertex Z"));
                }
            } else if (trimmed.startsWith("f ") || trimmed.startsWith("f\t")) {
                String[] parts = trimmed.substring(1).trim().split("\\s+");
                if (parts.length >= 3) {
                    int totalVerts = vertsList.size() / 3;
                    int[] face = new int[parts.length];
                    for (int i = 0; i < parts.length; i++) {
                        String tok = parts[i];
                        int slash = tok.indexOf('/');
                        String vStr = (slash >= 0) ? tok.substring(0, slash) : tok;
                        int rawIdx = parseFaceIndex(vStr);
                        int resolved = (rawIdx > 0) ? (rawIdx - 1) : (totalVerts + rawIdx);
                        if ((resolved < 0) || (resolved >= totalVerts)) {
                            throw new IllegalArgumentException("OBJ vertex index out of range: " + rawIdx);
                        }
                        face[i] = resolved;
                    }
                    for (int i = 1; i + 1 < face.length; i++) {
                        idxList.add(face[0]);
                        idxList.add(face[i]);
                        idxList.add(face[i + 1]);
                        if ((idxList.size() / 3) > MAX_TRIANGLES) {
                            throw new IllegalArgumentException("OBJ triangle count exceeds maximum (" + MAX_TRIANGLES + ")");
                        }
                    }
                }
            }
        }
        if (vertsList.isEmpty() || idxList.isEmpty()) {
            throw new IllegalArgumentException("No geometry found in OBJ");
        }
        double[] verts = new double[vertsList.size()];
        for (int i = 0; i < vertsList.size(); i++) {
            verts[i] = vertsList.get(i);
        }
        int[] idx = new int[idxList.size()];
        for (int i = 0; i < idxList.size(); i++) {
            idx[i] = idxList.get(i);
        }
        return new Mesh3D(name, role, color, verts, idx);
    }

    public Mesh3D transformed(double tx, double ty, double tz,
            double rxDeg, double ryDeg, double rzDeg,
            double sx, double sy, double sz, String align) {
        double rx = Math.toRadians(rxDeg);
        double ry = Math.toRadians(ryDeg);
        double rz = Math.toRadians(rzDeg);
        double cx = Math.cos(rx), sxR = Math.sin(rx);
        double cy = Math.cos(ry), syR = Math.sin(ry);
        double cz = Math.cos(rz), szR = Math.sin(rz);

        double[] out = new double[vertices_.length];
        for (int i = 0; i < vertices_.length; i += 3) {
            double x = vertices_[i] * sx;
            double y = vertices_[i + 1] * sy;
            double z = vertices_[i + 2] * sz;
            // Rx
            double y1 = y * cx - z * sxR;
            double z1 = y * sxR + z * cx;
            // Ry
            double x2 = x * cy + z1 * syR;
            double z2 = -x * syR + z1 * cy;
            // Rz
            double x3 = x2 * cz - y1 * szR;
            double y3 = x2 * szR + y1 * cz;
            out[i] = x3;
            out[i + 1] = y3;
            out[i + 2] = z2;
        }

        double[] b = computeBounds(out);
        double ax = 0.0d, ay = 0.0d, az = 0.0d;
        if (align != null) {
            String mode = align.trim().toUpperCase(Locale.ROOT);
            switch (mode) {
                case "TOP_AT_Z0" -> {
                    ax = -(b[0] + b[3]) * 0.5d;
                    ay = -(b[1] + b[4]) * 0.5d;
                    az = -b[5];
                }
                case "BOTTOM_AT_Z0" -> {
                    ax = -(b[0] + b[3]) * 0.5d;
                    ay = -(b[1] + b[4]) * 0.5d;
                    az = -b[2];
                }
                case "CENTER_XY" -> {
                    ax = -(b[0] + b[3]) * 0.5d;
                    ay = -(b[1] + b[4]) * 0.5d;
                }
                case "ORIGIN_MIN" -> {
                    ax = -b[0];
                    ay = -b[1];
                    az = -b[2];
                }
                default -> {
                }
            }
        }
        for (int i = 0; i < out.length; i += 3) {
            out[i] += ax + tx;
            out[i + 1] += ay + ty;
            out[i + 2] += az + tz;
        }
        return new Mesh3D(name_, role_, colorHex_, out, indices_);
    }

    /**
     * Intersects a vertical ray along Z at {@code (x, y)} with the mesh triangles.
     *
     * @return {@code [minZ, maxZ]} or {@code null} if the ray misses the mesh
     */
    public double[] intersectVerticalRay(double x, double y) {
        if ((x < bounds_[0] - 1e-6d) || (x > bounds_[3] + 1e-6d)
                || (y < bounds_[1] - 1e-6d) || (y > bounds_[4] + 1e-6d)) {
            return null;
        }
        double minZ = Double.POSITIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;
        boolean hit = false;

        for (int t = 0; t < indices_.length; t += 3) {
            int i0 = indices_[t] * 3;
            int i1 = indices_[t + 1] * 3;
            int i2 = indices_[t + 2] * 3;
            double x0 = vertices_[i0], y0 = vertices_[i0 + 1], z0 = vertices_[i0 + 2];
            double x1 = vertices_[i1], y1 = vertices_[i1 + 1], z1 = vertices_[i1 + 2];
            double x2 = vertices_[i2], y2 = vertices_[i2 + 1], z2 = vertices_[i2 + 2];

            double triMinX = Math.min(x0, Math.min(x1, x2));
            double triMaxX = Math.max(x0, Math.max(x1, x2));
            if ((x < triMinX - 1e-7d) || (x > triMaxX + 1e-7d)) {
                continue;
            }
            double triMinY = Math.min(y0, Math.min(y1, y2));
            double triMaxY = Math.max(y0, Math.max(y1, y2));
            if ((y < triMinY - 1e-7d) || (y > triMaxY + 1e-7d)) {
                continue;
            }

            // 2D barycentric test in XY
            double denom = (y1 - y2) * (x0 - x2) + (x2 - x1) * (y0 - y2);
            if (Math.abs(denom) < 1e-12d) {
                continue;
            }
            double w0 = ((y1 - y2) * (x - x2) + (x2 - x1) * (y - y2)) / denom;
            double w1 = ((y2 - y0) * (x - x2) + (x0 - x2) * (y - y2)) / denom;
            double w2 = 1.0d - w0 - w1;
            if ((w0 >= -1e-6d) && (w1 >= -1e-6d) && (w2 >= -1e-6d)) {
                double zHit = w0 * z0 + w1 * z1 + w2 * z2;
                if (zHit < minZ) minZ = zHit;
                if (zHit > maxZ) maxZ = zHit;
                hit = true;
            }
        }
        return hit ? new double[]{minZ, maxZ} : null;
    }

    /**
     * Conservative check whether a vertical cylinder (tool) overlaps the mesh bounding volume or triangles.
     */
    public boolean intersectsCylinder(double cx, double cy, double zBottom, double zTop, double radius) {
        if ((cx + radius < bounds_[0]) || (cx - radius > bounds_[3])
                || (cy + radius < bounds_[1]) || (cy - radius > bounds_[4])
                || (zTop < bounds_[2]) || (zBottom > bounds_[5])) {
            return false;
        }
        double rSq = radius * radius;
        for (int t = 0; t < indices_.length; t += 3) {
            int i0 = indices_[t] * 3;
            int i1 = indices_[t + 1] * 3;
            int i2 = indices_[t + 2] * 3;
            double x0 = vertices_[i0], y0 = vertices_[i0 + 1], z0 = vertices_[i0 + 2];
            double x1 = vertices_[i1], y1 = vertices_[i1 + 1], z1 = vertices_[i1 + 2];
            double x2 = vertices_[i2], y2 = vertices_[i2 + 1], z2 = vertices_[i2 + 2];

            double triMinZ = Math.min(z0, Math.min(z1, z2));
            double triMaxZ = Math.max(z0, Math.max(z1, z2));
            if ((zTop < triMinZ) || (zBottom > triMaxZ)) {
                continue;
            }
            double triMinX = Math.min(x0, Math.min(x1, x2));
            double triMaxX = Math.max(x0, Math.max(x1, x2));
            double triMinY = Math.min(y0, Math.min(y1, y2));
            double triMaxY = Math.max(y0, Math.max(y1, y2));
            double nearX = Math.max(triMinX, Math.min(cx, triMaxX));
            double nearY = Math.max(triMinY, Math.min(cy, triMaxY));
            double dx = cx - nearX;
            double dy = cy - nearY;
            if ((dx * dx + dy * dy) <= rSq + 1e-6d) {
                return true;
            }
        }
        return false;
    }

    public String toAsciiStl(String solidName) {
        String solid = ((solidName != null) && !solidName.isBlank()) ? solidName.trim() : name_;
        StringBuilder sb = new StringBuilder(Math.max(1024, triangleCount() * 140));
        sb.append("solid ").append(solid).append('\n');
        for (int t = 0; t < indices_.length; t += 3) {
            int i0 = indices_[t] * 3;
            int i1 = indices_[t + 1] * 3;
            int i2 = indices_[t + 2] * 3;
            double x0 = vertices_[i0], y0 = vertices_[i0 + 1], z0 = vertices_[i0 + 2];
            double x1 = vertices_[i1], y1 = vertices_[i1 + 1], z1 = vertices_[i1 + 2];
            double x2 = vertices_[i2], y2 = vertices_[i2 + 1], z2 = vertices_[i2 + 2];

            double ux = x1 - x0, uy = y1 - y0, uz = z1 - z0;
            double vx = x2 - x0, vy = y2 - y0, vz = z2 - z0;
            double nx = uy * vz - uz * vy;
            double ny = uz * vx - ux * vz;
            double nz = ux * vy - uy * vx;
            double nLen = Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (nLen > 1e-12d) {
                nx /= nLen;
                ny /= nLen;
                nz /= nLen;
            } else {
                nx = 0.0d;
                ny = 0.0d;
                nz = 1.0d;
            }

            sb.append(String.format(Locale.ROOT, "  facet normal %.6g %.6g %.6g%n", nx, ny, nz));
            sb.append("    outer loop\n");
            sb.append(String.format(Locale.ROOT, "      vertex %.6g %.6g %.6g%n", x0, y0, z0));
            sb.append(String.format(Locale.ROOT, "      vertex %.6g %.6g %.6g%n", x1, y1, z1));
            sb.append(String.format(Locale.ROOT, "      vertex %.6g %.6g %.6g%n", x2, y2, z2));
            sb.append("    endloop\n");
            sb.append("  endfacet\n");
        }
        sb.append("endsolid ").append(solid).append('\n');
        return sb.toString();
    }

    public JsonObject toSummaryJsonObject() {
        JsonObject obj = new JsonObject();
        obj.addProperty("name", name_);
        obj.addProperty("role", role_.name());
        obj.addProperty("color", colorHex_);
        obj.addProperty("vertexCount", vertexCount());
        obj.addProperty("triangleCount", triangleCount());
        JsonObject bounds = new JsonObject();
        JsonArray min = new JsonArray();
        min.add(bounds_[0]); min.add(bounds_[1]); min.add(bounds_[2]);
        JsonArray max = new JsonArray();
        max.add(bounds_[3]); max.add(bounds_[4]); max.add(bounds_[5]);
        bounds.add("min", min);
        bounds.add("max", max);
        obj.add("bounds", bounds);
        return obj;
    }
}
