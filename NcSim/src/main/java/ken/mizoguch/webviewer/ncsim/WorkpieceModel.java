package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Machinable 3D workpiece stock supporting 2.5D heightfield milling (including imported 3D meshes)
 * and 1D-revolved lathe turning, material removal tracking, collision detection, and STL export.
 *
 * @author mizoguch-ken
 */
public final class WorkpieceModel {

    public enum Mode {
        HEIGHTFIELD,
        LATHE_PROFILE
    }

    public record CollisionEvent(int segmentIndex, int lineNumber, String type,
            double x, double y, double z, double depthMm, String message) {

        public JsonObject toJsonObject() {
            JsonObject obj = new JsonObject();
            obj.addProperty("segmentIndex", segmentIndex);
            obj.addProperty("line", lineNumber);
            obj.addProperty("type", type);
            obj.addProperty("x", x);
            obj.addProperty("y", y);
            obj.addProperty("z", z);
            obj.addProperty("depthMm", depthMm);
            obj.addProperty("message", message);
            return obj;
        }
    }

    public static final int DEFAULT_MILL_RES = 120;
    public static final int DEFAULT_LATHE_RES = 240;
    public static final int MAX_MILL_RES = 400;
    public static final int MAX_LATHE_RES = 1000;
    public static final int MAX_STORED_COLLISIONS = 512;

    private final Mode mode_;
    private final String shapeName_;

    // Heightfield state
    private final double minX_;
    private final double maxX_;
    private final double minY_;
    private final double maxY_;
    private final int nx_;
    private final int ny_;
    private final double dx_;
    private final double dy_;
    private final double cellArea_;
    private final float[] initialZTop_;
    private final float[] currentZTop_;
    private final float[] zBottom_;
    private final boolean[] mask_;

    // Lathe state
    private final double minZ_;
    private final double maxZ_;
    private final int nz_;
    private final double dz_;
    private final float[] initialRadius_;
    private final float[] currentRadius_;

    private final short[] lastTool_;
    private final boolean[] rapidHit_;
    private final double initialVolumeMm3_;
    private double removedVolumeMm3_ = 0.0d;

    private final List<CollisionEvent> collisions_ = new ArrayList<>();
    private int rapidCollisionCount_ = 0;
    private int spindleOffCutCount_ = 0;
    private int fixtureCollisionCount_ = 0;

    private WorkpieceModel(String shapeName, double minX, double maxX, double minY, double maxY,
            int nx, int ny, float[] initialZTop, float[] zBottom, boolean[] mask) {
        mode_ = Mode.HEIGHTFIELD;
        shapeName_ = shapeName;
        minX_ = minX;
        maxX_ = maxX;
        minY_ = minY;
        maxY_ = maxY;
        nx_ = nx;
        ny_ = ny;
        dx_ = (maxX - minX) / nx;
        dy_ = (maxY - minY) / ny;
        cellArea_ = dx_ * dy_;
        initialZTop_ = initialZTop;
        currentZTop_ = Arrays.copyOf(initialZTop, initialZTop.length);
        zBottom_ = zBottom;
        mask_ = mask;
        minZ_ = 0.0d;
        maxZ_ = 0.0d;
        nz_ = 0;
        dz_ = 0.0d;
        initialRadius_ = new float[0];
        currentRadius_ = new float[0];
        lastTool_ = new short[nx * ny];
        rapidHit_ = new boolean[nx * ny];

        double vol = 0.0d;
        for (int i = 0; i < initialZTop.length; i++) {
            if (mask[i]) {
                vol += Math.max(0.0d, initialZTop[i] - zBottom[i]) * cellArea_;
            }
        }
        initialVolumeMm3_ = vol;
    }

    private WorkpieceModel(String shapeName, double minZ, double maxZ, int nz, float[] initialRadius) {
        mode_ = Mode.LATHE_PROFILE;
        shapeName_ = shapeName;
        minX_ = 0.0d;
        maxX_ = 0.0d;
        minY_ = 0.0d;
        maxY_ = 0.0d;
        nx_ = 0;
        ny_ = 0;
        dx_ = 0.0d;
        dy_ = 0.0d;
        cellArea_ = 0.0d;
        initialZTop_ = new float[0];
        currentZTop_ = new float[0];
        zBottom_ = new float[0];
        mask_ = new boolean[0];
        minZ_ = minZ;
        maxZ_ = maxZ;
        nz_ = nz;
        dz_ = (maxZ - minZ) / nz;
        initialRadius_ = initialRadius;
        currentRadius_ = Arrays.copyOf(initialRadius, initialRadius.length);
        lastTool_ = new short[nz];
        rapidHit_ = new boolean[nz];

        double vol = 0.0d;
        for (float r : initialRadius) {
            vol += Math.PI * r * r * dz_;
        }
        initialVolumeMm3_ = vol;
    }

    private WorkpieceModel(WorkpieceModel src) {
        mode_ = src.mode_;
        shapeName_ = src.shapeName_;
        minX_ = src.minX_;
        maxX_ = src.maxX_;
        minY_ = src.minY_;
        maxY_ = src.maxY_;
        nx_ = src.nx_;
        ny_ = src.ny_;
        dx_ = src.dx_;
        dy_ = src.dy_;
        cellArea_ = src.cellArea_;
        initialZTop_ = src.initialZTop_;
        currentZTop_ = Arrays.copyOf(src.currentZTop_, src.currentZTop_.length);
        zBottom_ = src.zBottom_;
        mask_ = src.mask_;
        minZ_ = src.minZ_;
        maxZ_ = src.maxZ_;
        nz_ = src.nz_;
        dz_ = src.dz_;
        initialRadius_ = src.initialRadius_;
        currentRadius_ = Arrays.copyOf(src.currentRadius_, src.currentRadius_.length);
        lastTool_ = Arrays.copyOf(src.lastTool_, src.lastTool_.length);
        rapidHit_ = Arrays.copyOf(src.rapidHit_, src.rapidHit_.length);
        initialVolumeMm3_ = src.initialVolumeMm3_;
        removedVolumeMm3_ = src.removedVolumeMm3_;
        collisions_.addAll(src.collisions_);
        rapidCollisionCount_ = src.rapidCollisionCount_;
        spindleOffCutCount_ = src.spindleOffCutCount_;
        fixtureCollisionCount_ = src.fixtureCollisionCount_;
    }

    public WorkpieceModel copy() {
        return new WorkpieceModel(this);
    }

    public static WorkpieceModel createBox(double minX, double maxX, double minY, double maxY,
            double minZ, double maxZ, int resX, int resY) {
        if ((minX >= maxX) || (minY >= maxY) || (minZ >= maxZ)) {
            throw new IllegalArgumentException("Invalid stock box bounds");
        }
        int nx = Math.max(16, Math.min(MAX_MILL_RES, resX));
        int ny = Math.max(16, Math.min(MAX_MILL_RES, resY));
        int n = nx * ny;
        float[] zTop = new float[n];
        float[] zBot = new float[n];
        boolean[] mask = new boolean[n];
        Arrays.fill(zTop, (float) maxZ);
        Arrays.fill(zBot, (float) minZ);
        Arrays.fill(mask, true);
        return new WorkpieceModel("BOX", minX, maxX, minY, maxY, nx, ny, zTop, zBot, mask);
    }

    public static WorkpieceModel createCylinderMill(double cx, double cy, double minZ, double maxZ,
            double diameter, int res) {
        if ((diameter <= 0.0d) || (minZ >= maxZ)) {
            throw new IllegalArgumentException("Invalid cylinder stock dimensions");
        }
        double r = diameter * 0.5d;
        int nSide = Math.max(16, Math.min(MAX_MILL_RES, res));
        double minX = cx - r, maxX = cx + r;
        double minY = cy - r, maxY = cy + r;
        double dx = (maxX - minX) / nSide;
        double dy = (maxY - minY) / nSide;
        float[] zTop = new float[nSide * nSide];
        float[] zBot = new float[nSide * nSide];
        boolean[] mask = new boolean[nSide * nSide];
        double rSq = r * r;
        for (int iy = 0; iy < nSide; iy++) {
            double y = minY + (iy + 0.5d) * dy;
            for (int ix = 0; ix < nSide; ix++) {
                double x = minX + (ix + 0.5d) * dx;
                int idx = iy * nSide + ix;
                if (((x - cx) * (x - cx) + (y - cy) * (y - cy)) <= rSq) {
                    mask[idx] = true;
                    zTop[idx] = (float) maxZ;
                    zBot[idx] = (float) minZ;
                }
            }
        }
        return new WorkpieceModel("CYLINDER", minX, maxX, minY, maxY, nSide, nSide, zTop, zBot, mask);
    }

    public static WorkpieceModel createLatheCylinder(double minZ, double maxZ, double diameter, int resZ) {
        if ((minZ >= maxZ) || (diameter <= 0.0d)) {
            throw new IllegalArgumentException("Invalid lathe cylinder stock");
        }
        int nz = Math.max(16, Math.min(MAX_LATHE_RES, resZ));
        float[] rad = new float[nz];
        Arrays.fill(rad, (float) (diameter * 0.5d));
        return new WorkpieceModel("LATHE_CYLINDER", minZ, maxZ, nz, rad);
    }

    public static WorkpieceModel fromMesh3D(Mesh3D mesh, int resX, int resY) {
        if (mesh == null) {
            throw new IllegalArgumentException("Mesh is null");
        }
        double minX = mesh.minX(), maxX = mesh.maxX();
        double minY = mesh.minY(), maxY = mesh.maxY();
        if ((maxX - minX < 1e-4d) || (maxY - minY < 1e-4d)) {
            throw new IllegalArgumentException("Mesh footprint in XY is too thin");
        }
        int nx = Math.max(16, Math.min(MAX_MILL_RES, resX));
        int ny = Math.max(16, Math.min(MAX_MILL_RES, resY));
        double dx = (maxX - minX) / nx;
        double dy = (maxY - minY) / ny;
        float[] zTop = new float[nx * ny];
        float[] zBot = new float[nx * ny];
        boolean[] mask = new boolean[nx * ny];
        int active = 0;

        for (int iy = 0; iy < ny; iy++) {
            double y = minY + (iy + 0.5d) * dy;
            for (int ix = 0; ix < nx; ix++) {
                double x = minX + (ix + 0.5d) * dx;
                double[] hit = mesh.intersectVerticalRay(x, y);
                int idx = iy * nx + ix;
                if (hit != null) {
                    mask[idx] = true;
                    zBot[idx] = (float) hit[0];
                    zTop[idx] = (float) hit[1];
                    active++;
                }
            }
        }
        if (active == 0) {
            // Fallback to bounding box if mesh is degenerate
            return createBox(minX, maxX, minY, maxY, mesh.minZ(), mesh.maxZ(), nx, ny);
        }
        return new WorkpieceModel("MESH:" + mesh.name(), minX, maxX, minY, maxY, nx, ny, zTop, zBot, mask);
    }

    public Mode mode() { return mode_; }
    public String shapeName() { return shapeName_; }
    public double minX() { return minX_; }
    public double maxX() { return maxX_; }
    public double minY() { return minY_; }
    public double maxY() { return maxY_; }
    public int nx() { return nx_; }
    public int ny() { return ny_; }
    public double dx() { return dx_; }
    public double dy() { return dy_; }
    public float[] initialZTop() { return initialZTop_; }
    public float[] currentZTop() { return currentZTop_; }
    public float[] zBottom() { return zBottom_; }
    public boolean[] mask() { return mask_; }
    public boolean[] rapidHit() { return rapidHit_; }
    public short[] lastTool() { return lastTool_; }
    public int lastToolAt(int index) { return ((index >= 0) && (index < lastTool_.length)) ? (lastTool_[index] & 0xFFFF) : 0; }
    public double minZ() { return minZ_; }
    public double maxZ() { return maxZ_; }
    public int nz() { return nz_; }
    public double dz() { return dz_; }
    public float[] initialRadius() { return initialRadius_; }
    public float[] currentRadius() { return currentRadius_; }
    public double initialVolumeMm3() { return initialVolumeMm3_; }
    public double removedVolumeMm3() { return removedVolumeMm3_; }
    public int rapidCollisionCount() { return rapidCollisionCount_; }
    public int spindleOffCutCount() { return spindleOffCutCount_; }
    public int fixtureCollisionCount() { return fixtureCollisionCount_; }

    public List<CollisionEvent> collisions() {
        return Collections.unmodifiableList(collisions_);
    }

    public void reset() {
        if (mode_ == Mode.HEIGHTFIELD) {
            System.arraycopy(initialZTop_, 0, currentZTop_, 0, initialZTop_.length);
        } else {
            System.arraycopy(initialRadius_, 0, currentRadius_, 0, initialRadius_.length);
        }
        Arrays.fill(lastTool_, (short) 0);
        Arrays.fill(rapidHit_, false);
        removedVolumeMm3_ = 0.0d;
        collisions_.clear();
        rapidCollisionCount_ = 0;
        spindleOffCutCount_ = 0;
        fixtureCollisionCount_ = 0;
    }

    public void applySegment(ToolpathSegment seg, GCodeTemplate.ToolSpec tool,
            boolean spindleRunning, boolean checkSpindleOff, List<Mesh3D> fixtures,
            double fromRatio, double toRatio) {
        if ((seg == null) || (toRatio <= fromRatio + 1e-9d)) {
            return;
        }
        if ((seg.type() == ToolpathSegment.SegmentType.DWELL)
                || (seg.type() == ToolpathSegment.SegmentType.TOOL_CHANGE)
                || (seg.type() == ToolpathSegment.SegmentType.SPINDLE)) {
            return;
        }
        boolean isRapid = (seg.type() == ToolpathSegment.SegmentType.RAPID)
                || (seg.type() == ToolpathSegment.SegmentType.HOME);

        GCodeTemplate.ToolSpec effectiveTool = (tool != null)
                ? tool
                : new GCodeTemplate.ToolSpec(0.0d, 6.0d, "Default");
        double radius = Math.max(0.2d, effectiveTool.diameter() * 0.5d);
        boolean isLaserCut = (seg.type() == ToolpathSegment.SegmentType.LASER_CUT)
                || (!isRapid && (seg.laserPower() > 0.0d));
        double laserKerfDepth = 0.0d;
        if (isLaserCut) {
            radius = (mode_ == Mode.HEIGHTFIELD) ? Math.max(0.25d, Math.min(dx_, dy_) * 0.6d) : 0.25d;
            laserKerfDepth = Math.max(0.15d, 0.6d * seg.laserPower());
        }

        double stepMm = (mode_ == Mode.HEIGHTFIELD)
                ? Math.max(0.15d, Math.min(dx_, dy_) * 0.45d)
                : Math.max(0.15d, dz_ * 0.45d);
        double spanLen = Math.max(seg.lengthMm() * (toRatio - fromRatio), 0.0d);
        int steps = Math.max(1, Math.min(4000, (int) Math.ceil(spanLen / stepMm)));

        double segMaxRapidDepth = 0.0d;
        double rapidHitX = 0.0d, rapidHitY = 0.0d, rapidHitZ = 0.0d;
        double segMaxSpindleOffDepth = 0.0d;
        double spindleHitX = 0.0d, spindleHitY = 0.0d, spindleHitZ = 0.0d;
        boolean fixtureHitReported = false;

        for (int s = 0; s <= steps; s++) {
            double u = fromRatio + (toRatio - fromRatio) * ((double) s / (double) steps);
            double[] p = seg.interpolateAt(u);
            double wx = p[0], wy = p[1], wz = p[2];

            if ((fixtures != null) && !fixtures.isEmpty() && !fixtureHitReported) {
                double zTop = wz + Math.max(10.0d, effectiveTool.fluteLength());
                for (Mesh3D fix : fixtures) {
                    if ((fix.role() == Mesh3D.Role.FIXTURE)
                            && fix.intersectsCylinder(wx, wy, wz, zTop, radius)) {
                        fixtureCollisionCount_++;
                        addCollision(new CollisionEvent(seg.index(), seg.lineNumber(),
                                "FIXTURE_COLLISION", wx, wy, wz, 0.0d,
                                "Tool collided with fixture '" + fix.name() + "'"));
                        fixtureHitReported = true;
                        break;
                    }
                }
            }

            if (mode_ == Mode.HEIGHTFIELD) {
                double cutZ = isLaserCut ? (wz - laserKerfDepth) : wz;
                double removedDepth = applyMillStamp(wx, wy, cutZ, radius, effectiveTool, seg.toolNumber(), isRapid);
                if (isRapid && (removedDepth > segMaxRapidDepth)) {
                    segMaxRapidDepth = removedDepth;
                    rapidHitX = wx; rapidHitY = wy; rapidHitZ = wz;
                } else if (!isRapid && checkSpindleOff && !spindleRunning && (removedDepth > segMaxSpindleOffDepth)) {
                    segMaxSpindleOffDepth = removedDepth;
                    spindleHitX = wx; spindleHitY = wy; spindleHitZ = wz;
                }
            } else {
                double removedDepth = applyLatheStamp(wx, wz, isRapid, seg.toolNumber());
                if (isRapid && (removedDepth > segMaxRapidDepth)) {
                    segMaxRapidDepth = removedDepth;
                    rapidHitX = wx; rapidHitY = wy; rapidHitZ = wz;
                }
            }
        }

        if (segMaxRapidDepth > 0.05d) {
            rapidCollisionCount_++;
            addCollision(new CollisionEvent(seg.index(), seg.lineNumber(),
                    "RAPID_COLLISION", rapidHitX, rapidHitY, rapidHitZ, segMaxRapidDepth,
                    String.format(Locale.ROOT, "Rapid move cut into stock (depth %.3f mm)", segMaxRapidDepth)));
        }
        if (segMaxSpindleOffDepth > 0.05d) {
            spindleOffCutCount_++;
            addCollision(new CollisionEvent(seg.index(), seg.lineNumber(),
                    "SPINDLE_OFF_CUT", spindleHitX, spindleHitY, spindleHitZ, segMaxSpindleOffDepth,
                    String.format(Locale.ROOT, "Cutting move with spindle stopped (depth %.3f mm)", segMaxSpindleOffDepth)));
        }
    }

    private double applyMillStamp(double tx, double ty, double tz, double radius,
            GCodeTemplate.ToolSpec tool, int toolNumber, boolean isRapid) {
        if ((tx + radius < minX_) || (tx - radius > maxX_)
                || (ty + radius < minY_) || (ty - radius > maxY_)) {
            return 0.0d;
        }
        int ix0 = Math.max(0, (int) Math.floor((tx - radius - minX_) / dx_));
        int ix1 = Math.min(nx_ - 1, (int) Math.floor((tx + radius - minX_) / dx_));
        int iy0 = Math.max(0, (int) Math.floor((ty - radius - minY_) / dy_));
        int iy1 = Math.min(ny_ - 1, (int) Math.floor((ty + radius - minY_) / dy_));
        double rSq = radius * radius;
        double maxRemovedDepth = 0.0d;

        double halfAngleRad = Math.toRadians(Math.max(10.0d, Math.min(179.0d, tool.tipAngleDeg())) * 0.5d);
        double cotHalf = 1.0d / Math.tan(halfAngleRad);

        for (int iy = iy0; iy <= iy1; iy++) {
            double cy = minY_ + (iy + 0.5d) * dy_;
            double ddy = cy - ty;
            for (int ix = ix0; ix <= ix1; ix++) {
                int idx = iy * nx_ + ix;
                if (!mask_[idx]) {
                    continue;
                }
                double cx = minX_ + (ix + 0.5d) * dx_;
                double ddx = cx - tx;
                double dSq = ddx * ddx + ddy * ddy;
                if (dSq > rSq) {
                    continue;
                }
                double toolZ = tz;
                switch (tool.type()) {
                    case BALL -> {
                        double offset = radius - Math.sqrt(Math.max(0.0d, rSq - dSq));
                        toolZ = tz + offset;
                    }
                    case BULLNOSE -> {
                        double rDist = Math.sqrt(dSq);
                        double cornerR = Math.min(tool.cornerRadius(), radius);
                        double flatR = Math.max(0.0d, radius - cornerR);
                        if (rDist > flatR && cornerR > 1e-6d) {
                            double dr = Math.min(cornerR, rDist - flatR);
                            toolZ = tz + cornerR - Math.sqrt(Math.max(0.0d, cornerR * cornerR - dr * dr));
                        } else {
                            toolZ = tz;
                        }
                    }
                    case DRILL, V_BIT, CHAMFER -> {
                        double rDist = Math.sqrt(dSq);
                        toolZ = tz + rDist * cotHalf;
                    }
                    default -> toolZ = tz;
                }

                float curZ = currentZTop_[idx];
                float clampedZ = (float) Math.max(zBottom_[idx], toolZ);
                if (clampedZ < curZ - 1e-5f) {
                    double depth = curZ - clampedZ;
                    currentZTop_[idx] = clampedZ;
                    removedVolumeMm3_ += depth * cellArea_;
                    lastTool_[idx] = (short) toolNumber;
                    if (isRapid) {
                        rapidHit_[idx] = true;
                    }
                    if (depth > maxRemovedDepth) {
                        maxRemovedDepth = depth;
                    }
                }
            }
        }
        return maxRemovedDepth;
    }

    private double applyLatheStamp(double wxRadius, double wz, boolean isRapid, int toolNumber) {
        if ((wz < minZ_) || (wz > maxZ_)) {
            return 0.0d;
        }
        int iz = Math.max(0, Math.min(nz_ - 1, (int) Math.floor((wz - minZ_) / dz_)));
        double targetR = Math.max(0.0d, wxRadius);
        float curR = currentRadius_[iz];
        if (targetR < curR - 1e-5d) {
            double depth = curR - targetR;
            double dVol = Math.PI * (curR * curR - targetR * targetR) * dz_;
            currentRadius_[iz] = (float) targetR;
            removedVolumeMm3_ += dVol;
            lastTool_[iz] = (short) toolNumber;
            if (isRapid) {
                rapidHit_[iz] = true;
            }
            return depth;
        }
        return 0.0d;
    }

    private void addCollision(CollisionEvent ev) {
        if (collisions_.size() < MAX_STORED_COLLISIONS) {
            collisions_.add(ev);
        }
    }

    public JsonObject toSummaryJsonObject() {
        JsonObject obj = new JsonObject();
        obj.addProperty("configured", true);
        obj.addProperty("mode", mode_.name());
        obj.addProperty("shape", shapeName_);
        if (mode_ == Mode.HEIGHTFIELD) {
            obj.addProperty("nx", nx_);
            obj.addProperty("ny", ny_);
            JsonObject bounds = new JsonObject();
            bounds.addProperty("minX", minX_);
            bounds.addProperty("maxX", maxX_);
            bounds.addProperty("minY", minY_);
            bounds.addProperty("maxY", maxY_);
            obj.add("bounds", bounds);
        } else {
            obj.addProperty("nz", nz_);
            JsonObject bounds = new JsonObject();
            bounds.addProperty("minZ", minZ_);
            bounds.addProperty("maxZ", maxZ_);
            obj.add("bounds", bounds);
        }
        double remaining = Math.max(0.0d, initialVolumeMm3_ - removedVolumeMm3_);
        double pct = (initialVolumeMm3_ > 1e-9d) ? (removedVolumeMm3_ / initialVolumeMm3_) * 100.0d : 0.0d;
        obj.addProperty("initialVolumeMm3", initialVolumeMm3_);
        obj.addProperty("removedVolumeMm3", removedVolumeMm3_);
        obj.addProperty("remainingVolumeMm3", remaining);
        obj.addProperty("removedPercent", pct);
        obj.addProperty("collisionCount", rapidCollisionCount_ + spindleOffCutCount_ + fixtureCollisionCount_);
        obj.addProperty("rapidCollisionCount", rapidCollisionCount_);
        obj.addProperty("spindleOffCutCount", spindleOffCutCount_);
        obj.addProperty("fixtureCollisionCount", fixtureCollisionCount_);
        JsonArray colArr = new JsonArray();
        for (CollisionEvent ev : collisions_) {
            colArr.add(ev.toJsonObject());
        }
        obj.add("collisions", colArr);
        return obj;
    }

    public JsonObject toHeightmapJsonObject(int maxDim) {
        int cap = Math.max(8, Math.min(200, (maxDim > 0) ? maxDim : 64));
        JsonObject obj = new JsonObject();
        obj.addProperty("mode", mode_.name());
        if (mode_ == Mode.HEIGHTFIELD) {
            int stepX = Math.max(1, (int) Math.ceil((double) nx_ / cap));
            int stepY = Math.max(1, (int) Math.ceil((double) ny_ / cap));
            int outNx = (nx_ + stepX - 1) / stepX;
            int outNy = (ny_ + stepY - 1) / stepY;
            obj.addProperty("nx", outNx);
            obj.addProperty("ny", outNy);
            obj.addProperty("minX", minX_);
            obj.addProperty("maxX", maxX_);
            obj.addProperty("minY", minY_);
            obj.addProperty("maxY", maxY_);
            JsonArray heights = new JsonArray();
            for (int iy = 0; iy < ny_; iy += stepY) {
                JsonArray row = new JsonArray();
                for (int ix = 0; ix < nx_; ix += stepX) {
                    int idx = iy * nx_ + ix;
                    if (mask_[idx]) {
                        row.add(currentZTop_[idx]);
                    } else {
                        row.add((Number) null);
                    }
                }
                heights.add(row);
            }
            obj.add("heights", heights);
        } else {
            int stepZ = Math.max(1, (int) Math.ceil((double) nz_ / cap));
            obj.addProperty("minZ", minZ_);
            obj.addProperty("maxZ", maxZ_);
            JsonArray radii = new JsonArray();
            for (int iz = 0; iz < nz_; iz += stepZ) {
                radii.add(currentRadius_[iz]);
            }
            obj.add("radii", radii);
        }
        return obj;
    }

    /**
     * Generates a closed 3D triangle mesh of the cut workpiece for STL export.
     */
    public Mesh3D toCutMesh3D() {
        if (mode_ == Mode.LATHE_PROFILE) {
            return buildLatheMesh3D();
        }
        int step = Math.max(1, (int) Math.ceil(Math.max(nx_, ny_) / 80.0d));
        int gx = (nx_ + step - 1) / step;
        int gy = (ny_ + step - 1) / step;
        List<Double> verts = new ArrayList<>(gx * gy * 6);
        List<Integer> idx = new ArrayList<>(gx * gy * 12);

        for (int iy = 0; iy < gy; iy++) {
            int sy = Math.min(ny_ - 1, iy * step);
            int syNext = Math.min(ny_ - 1, sy + step);
            double y0 = minY_ + sy * dy_;
            double y1 = minY_ + (syNext + 1) * dy_;
            for (int ix = 0; ix < gx; ix++) {
                int sx = Math.min(nx_ - 1, ix * step);
                int sxNext = Math.min(nx_ - 1, sx + step);
                int cellIdx = sy * nx_ + sx;
                if (!mask_[cellIdx]) {
                    continue;
                }
                double x0 = minX_ + sx * dx_;
                double x1 = minX_ + (sxNext + 1) * dx_;
                double zt = currentZTop_[cellIdx];
                double zb = zBottom_[cellIdx];
                int base = verts.size() / 3;
                // 8 corners of cell column
                addV(verts, x0, y0, zb); addV(verts, x1, y0, zb);
                addV(verts, x1, y1, zb); addV(verts, x0, y1, zb);
                addV(verts, x0, y0, zt); addV(verts, x1, y0, zt);
                addV(verts, x1, y1, zt); addV(verts, x0, y1, zt);
                // Top & bottom
                addT(idx, base + 4, base + 5, base + 6); addT(idx, base + 4, base + 6, base + 7);
                addT(idx, base, base + 2, base + 1); addT(idx, base, base + 3, base + 2);
                // Outer boundary walls or height steps
                addT(idx, base, base + 1, base + 5); addT(idx, base, base + 5, base + 4);
                addT(idx, base + 2, base + 3, base + 7); addT(idx, base + 2, base + 7, base + 6);
                addT(idx, base, base + 4, base + 7); addT(idx, base, base + 7, base + 3);
                addT(idx, base + 1, base + 2, base + 6); addT(idx, base + 1, base + 6, base + 5);
            }
        }
        double[] vArr = new double[verts.size()];
        for (int i = 0; i < verts.size(); i++) {
            vArr[i] = verts.get(i);
        }
        int[] iArr = new int[idx.size()];
        for (int i = 0; i < idx.size(); i++) {
            iArr[i] = idx.get(i);
        }
        return new Mesh3D("cut-stock", Mesh3D.Role.STOCK, "#38bdf8", vArr, iArr);
    }

    private Mesh3D buildLatheMesh3D() {
        int radSegs = 24;
        int zStep = Math.max(1, nz_ / 80);
        List<Double> verts = new ArrayList<>();
        List<Integer> idx = new ArrayList<>();
        for (int iz = 0; iz < nz_; iz += zStep) {
            int izEnd = Math.min(nz_, iz + zStep);
            double z0 = minZ_ + iz * dz_;
            double z1 = minZ_ + izEnd * dz_;
            double r = Math.max(0.05d, currentRadius_[iz]);
            int base = verts.size() / 3;
            addV(verts, 0.0d, 0.0d, z0);
            addV(verts, 0.0d, 0.0d, z1);
            for (int k = 0; k < radSegs; k++) {
                double a = (2.0d * Math.PI * k) / radSegs;
                double x = r * Math.cos(a);
                double y = r * Math.sin(a);
                addV(verts, x, y, z0);
                addV(verts, x, y, z1);
            }
            for (int k = 0; k < radSegs; k++) {
                int kn = (k + 1) % radSegs;
                int b0 = base + 2 + k * 2;
                int t0 = b0 + 1;
                int b1 = base + 2 + kn * 2;
                int t1 = b1 + 1;
                addT(idx, base, b1, b0);
                addT(idx, base + 1, t0, t1);
                addT(idx, b0, b1, t1);
                addT(idx, b0, t1, t0);
            }
        }
        double[] vArr = new double[verts.size()];
        for (int i = 0; i < verts.size(); i++) {
            vArr[i] = verts.get(i);
        }
        int[] iArr = new int[idx.size()];
        for (int i = 0; i < idx.size(); i++) {
            iArr[i] = idx.get(i);
        }
        return new Mesh3D("cut-lathe-stock", Mesh3D.Role.STOCK, "#38bdf8", vArr, iArr);
    }

    private static void addV(List<Double> list, double x, double y, double z) {
        list.add(x); list.add(y); list.add(z);
    }

    private static void addT(List<Integer> list, int a, int b, int c) {
        list.add(a); list.add(b); list.add(c);
    }
}
