package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * Immutable motion or controller event segment produced by G-code simulation.
 *
 * @author mizoguch-ken
 */
public final class ToolpathSegment {

    public enum SegmentType {
        RAPID,
        LINEAR,
        ARC_CW,
        ARC_CCW,
        EXTRUDE,
        LASER_CUT,
        DWELL,
        TOOL_CHANGE,
        SPINDLE,
        HOME
    }

    private final int index_;
    private final int lineNumber_;
    private final int nNumber_;
    private final SegmentType type_;
    private final double x0_;
    private final double y0_;
    private final double z0_;
    private final double a0_;
    private final double e0_;
    private final double x1_;
    private final double y1_;
    private final double z1_;
    private final double a1_;
    private final double e1_;
    private final double mx0_;
    private final double my0_;
    private final double mz0_;
    private final double mx1_;
    private final double my1_;
    private final double mz1_;
    private final GCodeTemplate.Plane plane_;
    private final double cx_;
    private final double cy_;
    private final double cz_;
    private final double radius_;
    private final double startAngleRad_;
    private final double sweepAngleRad_;
    private final double feedMmPerMin_;
    private final double spindleRpm_;
    private final boolean spindleOn_;
    private final double laserPower_;
    private final int toolNumber_;
    private final double lengthMm_;
    private final double durationSec_;
    private final double startTimeSec_;
    private final double endTimeSec_;
    private final double extrusionMm_;
    private final String programId_;
    private final int programNumber_;
    private final String programSource_;

    private ToolpathSegment(Builder b) {
        index_ = b.index;
        lineNumber_ = b.lineNumber;
        nNumber_ = b.nNumber;
        type_ = b.type;
        x0_ = b.x0;
        y0_ = b.y0;
        z0_ = b.z0;
        a0_ = b.a0;
        e0_ = b.e0;
        x1_ = b.x1;
        y1_ = b.y1;
        z1_ = b.z1;
        a1_ = b.a1;
        e1_ = b.e1;
        mx0_ = b.mx0;
        my0_ = b.my0;
        mz0_ = b.mz0;
        mx1_ = b.mx1;
        my1_ = b.my1;
        mz1_ = b.mz1;
        plane_ = b.plane;
        cx_ = b.cx;
        cy_ = b.cy;
        cz_ = b.cz;
        radius_ = b.radius;
        startAngleRad_ = b.startAngleRad;
        sweepAngleRad_ = b.sweepAngleRad;
        feedMmPerMin_ = b.feedMmPerMin;
        spindleRpm_ = b.spindleRpm;
        spindleOn_ = b.spindleOn;
        laserPower_ = b.laserPower;
        toolNumber_ = b.toolNumber;
        lengthMm_ = b.lengthMm;
        durationSec_ = b.durationSec;
        startTimeSec_ = b.startTimeSec;
        endTimeSec_ = b.endTimeSec;
        extrusionMm_ = b.extrusionMm;
        programId_ = b.programId;
        programNumber_ = b.programNumber;
        programSource_ = b.programSource;
    }

    public int index() {
        return index_;
    }

    public int lineNumber() {
        return lineNumber_;
    }

    public int nNumber() {
        return nNumber_;
    }

    public SegmentType type() {
        return type_;
    }

    public double x0() {
        return x0_;
    }

    public double y0() {
        return y0_;
    }

    public double z0() {
        return z0_;
    }

    public double a0() {
        return a0_;
    }

    public double e0() {
        return e0_;
    }

    public double x1() {
        return x1_;
    }

    public double y1() {
        return y1_;
    }

    public double z1() {
        return z1_;
    }

    public double a1() {
        return a1_;
    }

    public double e1() {
        return e1_;
    }

    public double mx0() {
        return mx0_;
    }

    public double my0() {
        return my0_;
    }

    public double mz0() {
        return mz0_;
    }

    public double mx1() {
        return mx1_;
    }

    public double my1() {
        return my1_;
    }

    public double mz1() {
        return mz1_;
    }

    public GCodeTemplate.Plane plane() {
        return plane_;
    }

    public double cx() {
        return cx_;
    }

    public double cy() {
        return cy_;
    }

    public double cz() {
        return cz_;
    }

    public double radius() {
        return radius_;
    }

    public double startAngleRad() {
        return startAngleRad_;
    }

    public double sweepAngleRad() {
        return sweepAngleRad_;
    }

    public double feedMmPerMin() {
        return feedMmPerMin_;
    }

    public double spindleRpm() {
        return spindleRpm_;
    }

    public boolean spindleOn() {
        return spindleOn_;
    }

    public double laserPower() {
        return laserPower_;
    }

    public int toolNumber() {
        return toolNumber_;
    }

    public double lengthMm() {
        return lengthMm_;
    }

    public double durationSec() {
        return durationSec_;
    }

    public double startTimeSec() {
        return startTimeSec_;
    }

    public double endTimeSec() {
        return endTimeSec_;
    }

    public double extrusionMm() {
        return extrusionMm_;
    }

    public String programId() {
        return programId_;
    }

    public int programNumber() {
        return programNumber_;
    }

    public String programSource() {
        return programSource_;
    }

    public boolean isArc() {
        return (type_ == SegmentType.ARC_CW) || (type_ == SegmentType.ARC_CCW);
    }

    public boolean isCuttingMove() {
        return (type_ == SegmentType.LINEAR)
                || (type_ == SegmentType.ARC_CW)
                || (type_ == SegmentType.ARC_CCW)
                || (type_ == SegmentType.EXTRUDE)
                || (type_ == SegmentType.LASER_CUT);
    }

    /**
     * Interpolates work and machine coordinates at normalized progress {@code t} in {@code [0, 1]}.
     *
     * @return {@code [wx, wy, wz, a, e, mx, my, mz]}
     */
    public double[] interpolateAt(double t) {
        double u = Math.max(0.0d, Math.min(1.0d, t));
        if (u <= 1e-9d) {
            return new double[]{x0_, y0_, z0_, a0_, e0_, mx0_, my0_, mz0_};
        }
        if (u >= 1.0d - 1e-9d) {
            return new double[]{x1_, y1_, z1_, a1_, e1_, mx1_, my1_, mz1_};
        }
        double wx;
        double wy;
        double wz;
        if (isArc() && (radius_ > 1e-9d)) {
            double angle = startAngleRad_ + sweepAngleRad_ * u;
            double cos = Math.cos(angle);
            double sin = Math.sin(angle);
            switch (plane_) {
                case ZX -> {
                    wz = cz_ + radius_ * cos;
                    wx = cx_ + radius_ * sin;
                    wy = y0_ + (y1_ - y0_) * u;
                }
                case YZ -> {
                    wy = cy_ + radius_ * cos;
                    wz = cz_ + radius_ * sin;
                    wx = x0_ + (x1_ - x0_) * u;
                }
                default -> {
                    wx = cx_ + radius_ * cos;
                    wy = cy_ + radius_ * sin;
                    wz = z0_ + (z1_ - z0_) * u;
                }
            }
        } else {
            wx = x0_ + (x1_ - x0_) * u;
            wy = y0_ + (y1_ - y0_) * u;
            wz = z0_ + (z1_ - z0_) * u;
        }
        double a = a0_ + (a1_ - a0_) * u;
        double e = e0_ + (e1_ - e0_) * u;
        double mx = mx0_ + (wx - x0_);
        double my = my0_ + (wy - y0_);
        double mz = mz0_ + (wz - z0_);
        return new double[]{wx, wy, wz, a, e, mx, my, mz};
    }

    /**
     * Samples the segment into polyline points {@code [x, y, z]} within chordal {@code toleranceMm}.
     */
    public double[][] samplePolyline(double toleranceMm) {
        if (!isArc() || (radius_ <= 1e-9d)) {
            return new double[][]{
                new double[]{x0_, y0_, z0_},
                new double[]{x1_, y1_, z1_}
            };
        }
        double tol = (toleranceMm > 1e-5d) ? toleranceMm : 0.05d;
        double ratio = Math.max(0.0d, 1.0d - tol / radius_);
        double maxStep = (ratio < 1.0d) ? 2.0d * Math.acos(ratio) : Math.PI / 18.0d;
        if (!Double.isFinite(maxStep) || (maxStep < 0.01d)) {
            maxStep = 0.01d;
        }
        int steps = Math.max(4, Math.min(720, (int) Math.ceil(Math.abs(sweepAngleRad_) / maxStep)));
        double[][] pts = new double[steps + 1][3];
        for (int i = 0; i <= steps; i++) {
            double[] pos = interpolateAt((double) i / (double) steps);
            pts[i][0] = pos[0];
            pts[i][1] = pos[1];
            pts[i][2] = pos[2];
        }
        return pts;
    }

    public JsonObject toJsonObject(boolean flattenArcs, double toleranceMm) {
        JsonObject obj = new JsonObject();
        obj.addProperty("index", index_);
        obj.addProperty("line", lineNumber_);
        if (nNumber_ >= 0) {
            obj.addProperty("n", nNumber_);
        }
        obj.addProperty("type", type_.name());
        obj.add("start", pointObj(x0_, y0_, z0_, a0_, e0_));
        obj.add("end", pointObj(x1_, y1_, z1_, a1_, e1_));
        if (isArc()) {
            obj.addProperty("plane", plane_.name());
            JsonObject center = new JsonObject();
            center.addProperty("x", cx_);
            center.addProperty("y", cy_);
            center.addProperty("z", cz_);
            obj.add("center", center);
            obj.addProperty("radius", radius_);
            obj.addProperty("startAngleRad", startAngleRad_);
            obj.addProperty("sweepAngleRad", sweepAngleRad_);
            if (flattenArcs) {
                JsonArray ptsArr = new JsonArray();
                for (double[] p : samplePolyline(toleranceMm)) {
                    JsonArray pt = new JsonArray();
                    pt.add(p[0]);
                    pt.add(p[1]);
                    pt.add(p[2]);
                    ptsArr.add(pt);
                }
                obj.add("points", ptsArr);
            }
        }
        obj.addProperty("feed", feedMmPerMin_);
        obj.addProperty("spindleRpm", spindleRpm_);
        obj.addProperty("laserPower", laserPower_);
        obj.addProperty("tool", toolNumber_);
        obj.addProperty("lengthMm", lengthMm_);
        obj.addProperty("durationSec", durationSec_);
        obj.addProperty("startTimeSec", startTimeSec_);
        obj.addProperty("endTimeSec", endTimeSec_);
        if (extrusionMm_ != 0.0d) {
            obj.addProperty("extrusionMm", extrusionMm_);
        }
        if (!programId_.isEmpty()) {
            obj.addProperty("programId", programId_);
        }
        if (programNumber_ > 0) {
            obj.addProperty("programNumber", programNumber_);
        }
        obj.addProperty("programSource", programSource_);
        return obj;
    }

    private static JsonObject pointObj(double x, double y, double z, double a, double e) {
        JsonObject p = new JsonObject();
        p.addProperty("x", x);
        p.addProperty("y", y);
        p.addProperty("z", z);
        if (a != 0.0d) {
            p.addProperty("a", a);
        }
        if (e != 0.0d) {
            p.addProperty("e", e);
        }
        return p;
    }

    public static final class Builder {

        private int index;
        private int lineNumber;
        private int nNumber = -1;
        private SegmentType type = SegmentType.LINEAR;
        private double x0;
        private double y0;
        private double z0;
        private double a0;
        private double e0;
        private double x1;
        private double y1;
        private double z1;
        private double a1;
        private double e1;
        private double mx0;
        private double my0;
        private double mz0;
        private double mx1;
        private double my1;
        private double mz1;
        private GCodeTemplate.Plane plane = GCodeTemplate.Plane.XY;
        private double cx;
        private double cy;
        private double cz;
        private double radius;
        private double startAngleRad;
        private double sweepAngleRad;
        private double feedMmPerMin;
        private double spindleRpm;
        private boolean spindleOn;
        private double laserPower;
        private int toolNumber;
        private double lengthMm;
        private double durationSec;
        private double startTimeSec;
        private double endTimeSec;
        private double extrusionMm;
        private String programId = "";
        private int programNumber = 0;
        private String programSource = "BUFFER";

        public Builder index(int index) {
            this.index = index;
            return this;
        }

        public Builder lineNumber(int lineNumber) {
            this.lineNumber = lineNumber;
            return this;
        }

        public Builder nNumber(int nNumber) {
            this.nNumber = nNumber;
            return this;
        }

        public Builder type(SegmentType type) {
            this.type = type;
            return this;
        }

        public Builder startWork(double x, double y, double z, double a, double e) {
            this.x0 = x;
            this.y0 = y;
            this.z0 = z;
            this.a0 = a;
            this.e0 = e;
            return this;
        }

        public Builder endWork(double x, double y, double z, double a, double e) {
            this.x1 = x;
            this.y1 = y;
            this.z1 = z;
            this.a1 = a;
            this.e1 = e;
            return this;
        }

        public Builder startMachine(double mx, double my, double mz) {
            this.mx0 = mx;
            this.my0 = my;
            this.mz0 = mz;
            return this;
        }

        public Builder endMachine(double mx, double my, double mz) {
            this.mx1 = mx;
            this.my1 = my;
            this.mz1 = mz;
            return this;
        }

        public Builder arc(GCodeTemplate.Plane plane, double cx, double cy, double cz,
                double radius, double startAngleRad, double sweepAngleRad) {
            this.plane = plane;
            this.cx = cx;
            this.cy = cy;
            this.cz = cz;
            this.radius = radius;
            this.startAngleRad = startAngleRad;
            this.sweepAngleRad = sweepAngleRad;
            return this;
        }

        public Builder feedMmPerMin(double feedMmPerMin) {
            this.feedMmPerMin = feedMmPerMin;
            return this;
        }

        public Builder spindleRpm(double spindleRpm) {
            this.spindleRpm = spindleRpm;
            return this;
        }

        public Builder spindleOn(boolean spindleOn) {
            this.spindleOn = spindleOn;
            return this;
        }

        public Builder laserPower(double laserPower) {
            this.laserPower = laserPower;
            return this;
        }

        public Builder toolNumber(int toolNumber) {
            this.toolNumber = toolNumber;
            return this;
        }

        public Builder lengthMm(double lengthMm) {
            this.lengthMm = lengthMm;
            return this;
        }

        public Builder durationSec(double durationSec) {
            this.durationSec = durationSec;
            return this;
        }

        public Builder startTimeSec(double startTimeSec) {
            this.startTimeSec = startTimeSec;
            return this;
        }

        public Builder endTimeSec(double endTimeSec) {
            this.endTimeSec = endTimeSec;
            return this;
        }

        public Builder extrusionMm(double extrusionMm) {
            this.extrusionMm = extrusionMm;
            return this;
        }

        public Builder programContext(String programId, int programNumber, String programSource) {
            this.programId = (programId != null) ? programId : "";
            this.programNumber = programNumber;
            this.programSource = ((programSource != null) && !programSource.isBlank()) ? programSource : "BUFFER";
            return this;
        }

        public ToolpathSegment build() {
            return new ToolpathSegment(this);
        }
    }
}
