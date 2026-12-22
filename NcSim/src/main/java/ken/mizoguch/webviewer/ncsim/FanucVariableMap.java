package ken.mizoguch.webviewer.ncsim;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import ken.mizoguch.webviewer.ncsim.GCodeTemplate.SystemVariableProfile;
import ken.mizoguch.webviewer.ncsim.GCodeTemplate.ToolOffsetMemory;
import ken.mizoguch.webviewer.ncsim.GCodeTemplate.ToolSpec;

/**
 * Model-specific Fanuc system variable mapping (0-M, 0i-MF, 16i/18i/21i-M, 30i/31i-B, 15i-M,
 * 0i-TF, 31i-TB) supporting Tool Offset Memory A/B/C, extended work offsets (G54.1 P1-P300),
 * executing-block modal mirrors (#4201-#4330), and extended common variables (#98000-#98499).
 */
public final class FanucVariableMap {

    private FanucVariableMap() {
    }

    public static int maxToolOffsets(SystemVariableProfile profile) {
        return switch (profile) {
            case STANDARD -> 99;
            case FANUC_0M, FANUC_0I_TF -> 200;
            case FANUC_0I_MF -> 400;
            case FANUC_16I_18I_21I_M, FANUC_30I_31I_B, FANUC_15I_M, FANUC_31I_TB -> 999;
        };
    }

    public static boolean supportsFiveDigitToolOffsets(SystemVariableProfile profile) {
        return (profile != SystemVariableProfile.STANDARD) && (profile != SystemVariableProfile.FANUC_0M);
    }

    public static int maxExtWorkOffsets(SystemVariableProfile profile) {
        return switch (profile) {
            case STANDARD, FANUC_0M, FANUC_0I_TF -> 0;
            case FANUC_0I_MF, FANUC_16I_18I_21I_M, FANUC_15I_M -> 48;
            case FANUC_30I_31I_B, FANUC_31I_TB -> 300;
        };
    }

    public static boolean supportsExecutingModal(SystemVariableProfile profile) {
        return switch (profile) {
            case FANUC_0I_MF, FANUC_30I_31I_B, FANUC_15I_M, FANUC_0I_TF, FANUC_31I_TB -> true;
            case STANDARD, FANUC_0M, FANUC_16I_18I_21I_M -> false;
        };
    }

    public static boolean supportsExtendedCommon(SystemVariableProfile profile) {
        return (profile == SystemVariableProfile.FANUC_30I_31I_B)
                || (profile == SystemVariableProfile.FANUC_31I_TB);
    }

    public static boolean supportsMemoryTypeVar(SystemVariableProfile profile) {
        return switch (profile) {
            case FANUC_0I_MF, FANUC_30I_31I_B, FANUC_0I_TF, FANUC_31I_TB -> true;
            case STANDARD, FANUC_0M, FANUC_16I_18I_21I_M, FANUC_15I_M -> false;
        };
    }

    public static boolean isLatheProfile(SystemVariableProfile profile) {
        return (profile == SystemVariableProfile.FANUC_0I_TF)
                || (profile == SystemVariableProfile.FANUC_31I_TB);
    }

    public static boolean isCommonVariable(SystemVariableProfile profile, int id) {
        return switch (profile) {
            case FANUC_0M -> ((id >= 100) && (id <= 149)) || ((id >= 500) && (id <= 531));
            case FANUC_30I_31I_B, FANUC_31I_TB ->
                    ((id >= 100) && (id <= 199)) || ((id >= 500) && (id <= 999))
                            || ((id >= 98000) && (id <= 98499));
            case STANDARD -> (id >= 100) && (id <= 999);
            case FANUC_0I_MF, FANUC_16I_18I_21I_M, FANUC_15I_M, FANUC_0I_TF ->
                    ((id >= 100) && (id <= 199)) || ((id >= 500) && (id <= 999));
        };
    }

    public static ToolOffsetMemory defaultMemoryFor(SystemVariableProfile profile) {
        return (profile == SystemVariableProfile.FANUC_0M) ? ToolOffsetMemory.MEMORY_A : ToolOffsetMemory.MEMORY_C;
    }

    public static JsonObject describeProfile(SystemVariableProfile profile, ToolOffsetMemory memory) {
        SystemVariableProfile p = (profile != null) ? profile : SystemVariableProfile.STANDARD;
        ToolOffsetMemory m = (memory != null) ? memory : defaultMemoryFor(p);
        JsonObject obj = new JsonObject();
        obj.addProperty("profile", p.name());
        obj.addProperty("toolOffsetMemory", m.name());
        obj.addProperty("memoryCode", m.code());
        obj.addProperty("maxToolOffsets", maxToolOffsets(p));
        obj.addProperty("supportsFiveDigitOffsets", supportsFiveDigitToolOffsets(p));
        obj.addProperty("maxExtWorkOffsets", maxExtWorkOffsets(p));
        obj.addProperty("supportsExecutingModal", supportsExecutingModal(p));
        obj.addProperty("supportsExtendedCommon", supportsExtendedCommon(p));
        obj.addProperty("supportsMemoryTypeVar", supportsMemoryTypeVar(p));
        obj.addProperty("isLathe", isLatheProfile(p));
        return obj;
    }

    public static JsonArray listProfilesJson() {
        JsonArray arr = new JsonArray();
        for (SystemVariableProfile p : SystemVariableProfile.values()) {
            arr.add(describeProfile(p, defaultMemoryFor(p)));
        }
        return arr;
    }

    static double readSystem(MachineState s, int id) {
        SystemVariableProfile profile = s.systemVariableProfile();
        ToolOffsetMemory mem = s.toolOffsetMemory();

        // Tool offsets (profile & Memory A/B/C aware)
        Double toolVal = readToolOffset(s, profile, mem, id);
        if (toolVal != null) {
            return toolVal;
        }

        // Extended work offsets G54.1 P1-P48 (#7001-#7960)
        int maxExt = maxExtWorkOffsets(profile);
        if ((maxExt >= 48) && (id >= 7001) && (id <= 7960)) {
            int offset = id - 7001;
            int p = (offset / 20) + 1;
            int axisIdx = (offset % 20) + 1;
            if ((p >= 1) && (p <= 48) && (axisIdx >= 1) && (axisIdx <= 4)) {
                return s.getExtWorkOffset(p, s.axisNameByIndex(axisIdx));
            }
        }
        // Extended work offsets G54.1 P1-P300 (#14001-#20000)
        if ((maxExt >= 300) && (id >= 14001) && (id <= 20000)) {
            int offset = id - 14001;
            int p = (offset / 20) + 1;
            int axisIdx = (offset % 20) + 1;
            if ((p >= 1) && (p <= 300) && (axisIdx >= 1) && (axisIdx <= 4)) {
                return s.getExtWorkOffset(p, s.axisNameByIndex(axisIdx));
            }
        }

        // Standard G54-G59 work offsets (#5221-#5324)
        if ((id >= 5221) && (id <= 5324)) {
            int offset = id - 5221;
            int csIdx = offset / 20;
            int axisIdx = (offset % 20) + 1;
            if ((csIdx >= 0) && (csIdx < 6) && (axisIdx >= 1) && (axisIdx <= 4)) {
                String cs = "G" + (54 + csIdx);
                return s.getWorkOffsetMap(cs).getOrDefault(s.axisNameByIndex(axisIdx), 0.0d);
            }
        }

        // Executing-block modal mirror (#4201-#4330)
        if (supportsExecutingModal(profile) && (id >= 4201) && (id <= 4330)) {
            return readCoreModal(s, profile, mem, id - 200);
        }

        // Memory type indicator (#3980)
        if (id == 3980) {
            return supportsMemoryTypeVar(profile) ? (double) mem.code() : s.systemOverrides().getOrDefault(id, 0.0d);
        }

        return readCoreModal(s, profile, mem, id);
    }

    private static double readCoreModal(MachineState s, SystemVariableProfile profile, ToolOffsetMemory mem, int id) {
        return switch (id) {
            case 3001 -> s.elapsedTimeSec() * 1000.0d + s.systemOverrides().getOrDefault(3001, 0.0d);
            case 3002 -> s.elapsedTimeSec() / 3600.0d + s.systemOverrides().getOrDefault(3002, 0.0d);
            case 3011 -> {
                Double ov = s.systemOverrides().get(3011);
                if (ov != null) yield ov;
                LocalDateTime now = LocalDateTime.now();
                yield now.getYear() * 10000.0d + now.getMonthValue() * 100.0d + now.getDayOfMonth();
            }
            case 3012 -> {
                Double ov = s.systemOverrides().get(3012);
                if (ov != null) yield ov;
                LocalDateTime now = LocalDateTime.now();
                yield now.getHour() * 10000.0d + now.getMinute() * 100.0d + now.getSecond();
            }
            case 3901 -> (double) s.partsMachined();
            case 3902 -> (double) s.partsRequired();
            case 4001 -> MachineState.parseCodeNumber(s.motionMode(), 0.0d);
            case 4002 -> switch (s.plane()) {
                case XY -> 17.0d;
                case ZX -> 18.0d;
                case YZ -> 19.0d;
            };
            case 4003 -> s.absoluteMode() ? 90.0d : 91.0d;
            case 4006 -> (s.units() == GCodeTemplate.Units.INCH) ? 20.0d : 21.0d;
            case 4007 -> MachineState.parseCodeNumber(s.cutterCompMode(), 40.0d);
            case 4008 -> s.toolLengthCompActive() ? 43.0d : 49.0d;
            case 4009 -> {
                double m = MachineState.parseCodeNumber(s.motionMode(), 80.0d);
                yield ((m >= 73.0d) && (m <= 85.0d)) ? m : 80.0d;
            }
            case 4010 -> s.cannedInitialRetract() ? 98.0d : 99.0d;
            case 4014 -> (s.activeExtWorkP() > 0) ? 54.1d : MachineState.parseCodeNumber(s.activeWorkCs(), 54.0d);
            case 4107 -> (double) s.cutterCompD();
            case 4109 -> s.feedMmPerMin();
            case 4111 -> (double) s.toolLengthH();
            case 4113 -> (double) s.lastMCode();
            case 4114 -> (double) s.currentSequenceNumber();
            case 4115 -> (double) s.currentProgramNumber();
            case 4119 -> s.spindleRpm();
            case 4120 -> (double) s.activeTool();
            case 4130 -> (double) s.activeExtWorkP();
            case 5001, 5041 -> s.workPosByAxis(s.axisNameByIndex(1));
            case 5002, 5042 -> s.workPosByAxis(s.axisNameByIndex(2));
            case 5003, 5043 -> s.workPosByAxis(s.axisNameByIndex(3));
            case 5004, 5044 -> s.workPosByAxis(s.axisNameByIndex(4));
            case 5021 -> s.machinePosByAxis(s.axisNameByIndex(1));
            case 5022 -> s.machinePosByAxis(s.axisNameByIndex(2));
            case 5023 -> s.machinePosByAxis(s.axisNameByIndex(3));
            case 5024 -> s.machinePosByAxis(s.axisNameByIndex(4));
            case 5061 -> s.systemOverrides().getOrDefault(5061, s.workPosByAxis(s.axisNameByIndex(1)));
            case 5062 -> s.systemOverrides().getOrDefault(5062, s.workPosByAxis(s.axisNameByIndex(2)));
            case 5063 -> s.systemOverrides().getOrDefault(5063, s.workPosByAxis(s.axisNameByIndex(3)));
            case 5064 -> s.systemOverrides().getOrDefault(5064, s.workPosByAxis(s.axisNameByIndex(4)));
            case 5081 -> activeToolOffsetForAxis(s, profile, mem, s.axisNameByIndex(1));
            case 5082 -> activeToolOffsetForAxis(s, profile, mem, s.axisNameByIndex(2));
            case 5083 -> activeToolOffsetForAxis(s, profile, mem, s.axisNameByIndex(3));
            case 5084 -> activeToolOffsetForAxis(s, profile, mem, s.axisNameByIndex(4));
            case 5201 -> s.getG92Offset(s.axisNameByIndex(1));
            case 5202 -> s.getG92Offset(s.axisNameByIndex(2));
            case 5203 -> s.getG92Offset(s.axisNameByIndex(3));
            case 5204 -> s.getG92Offset(s.axisNameByIndex(4));
            default -> s.systemOverrides().getOrDefault(id, 0.0d);
        };
    }

    private static double activeToolOffsetForAxis(MachineState s, SystemVariableProfile profile,
            ToolOffsetMemory mem, String axis) {
        if (isLatheProfile(profile)) {
            int t = s.activeTool();
            if (t <= 0) return 0.0d;
            if ("X".equals(axis)) {
                return s.latheXGeomOffsets().getOrDefault(t, 0.0d) + s.latheXWearOffsets().getOrDefault(t, 0.0d);
            }
            if ("Z".equals(axis)) {
                ToolSpec spec = s.toolTable().get(t);
                double zGeom = (spec != null) ? spec.lengthOffset() : 0.0d;
                return zGeom + s.lengthWearOffsets().getOrDefault(t, 0.0d);
            }
            return 0.0d;
        }
        return "Z".equals(axis) ? s.activeToolLengthOffset() : 0.0d;
    }

    private static Double readToolOffset(MachineState s, SystemVariableProfile profile, ToolOffsetMemory mem, int id) {
        if (profile == SystemVariableProfile.STANDARD) {
            if ((id >= 2001) && (id <= 2099)) {
                ToolSpec spec = s.toolTable().get(id - 2000);
                return (spec != null) ? spec.lengthOffset() : 0.0d;
            }
            return null;
        }

        int maxOff = maxToolOffsets(profile);
        boolean has5 = supportsFiveDigitToolOffsets(profile);

        if (isLatheProfile(profile)) {
            if ((id >= 2001) && (id <= 2099)) return s.latheXWearOffsets().getOrDefault(id - 2000, 0.0d);
            if ((id >= 2101) && (id <= 2199)) return s.lengthWearOffsets().getOrDefault(id - 2100, 0.0d);
            if ((id >= 2201) && (id <= 2299)) return s.radiusWearOffsets().getOrDefault(id - 2200, 0.0d);
            if ((id >= 2301) && (id <= 2399)) return (double) s.latheTipDirections().getOrDefault(id - 2300, 0);
            if ((id >= 2701) && (id <= 2799)) return s.latheXGeomOffsets().getOrDefault(id - 2700, 0.0d);
            if ((id >= 2801) && (id <= 2899)) {
                ToolSpec spec = s.toolTable().get(id - 2800);
                return (spec != null) ? spec.lengthOffset() : 0.0d;
            }
            if ((id >= 2901) && (id <= 2999)) {
                ToolSpec spec = s.toolTable().get(id - 2900);
                return (spec != null) ? spec.diameter() * 0.5d : 0.0d;
            }
            if (has5) {
                if ((id >= 10001) && (id <= 10000 + maxOff)) return s.latheXWearOffsets().getOrDefault(id - 10000, 0.0d);
                if ((id >= 11001) && (id <= 11000 + maxOff)) return s.lengthWearOffsets().getOrDefault(id - 11000, 0.0d);
                if ((id >= 12001) && (id <= 12000 + maxOff)) return s.radiusWearOffsets().getOrDefault(id - 12000, 0.0d);
                if ((id >= 13001) && (id <= 13000 + maxOff)) return (double) s.latheTipDirections().getOrDefault(id - 13000, 0);
                if ((id >= 15001) && (id <= 15000 + maxOff)) return s.latheXGeomOffsets().getOrDefault(id - 15000, 0.0d);
                if ((id >= 16001) && (id <= 16000 + maxOff)) {
                    ToolSpec spec = s.toolTable().get(id - 16000);
                    return (spec != null) ? spec.lengthOffset() : 0.0d;
                }
                if ((id >= 17001) && (id <= 17000 + maxOff)) {
                    ToolSpec spec = s.toolTable().get(id - 17000);
                    return (spec != null) ? spec.diameter() * 0.5d : 0.0d;
                }
            }
            return null;
        }

        // Milling M-series profiles
        if (mem == ToolOffsetMemory.MEMORY_A) {
            if ((id >= 2001) && (id <= 2200)) {
                ToolSpec spec = s.toolTable().get(id - 2000);
                return (spec != null) ? spec.lengthOffset() : 0.0d;
            }
            if (has5 && (id >= 10001) && (id <= 10000 + maxOff)) {
                ToolSpec spec = s.toolTable().get(id - 10000);
                return (spec != null) ? spec.lengthOffset() : 0.0d;
            }
            return null;
        }
        // MEMORY_B & MEMORY_C share H wear/geom ranges
        if ((id >= 2001) && (id <= 2200)) return s.lengthWearOffsets().getOrDefault(id - 2000, 0.0d);
        if ((id >= 2201) && (id <= 2400)) {
            ToolSpec spec = s.toolTable().get(id - 2200);
            return (spec != null) ? spec.lengthOffset() : 0.0d;
        }
        if (has5 && (id >= 10001) && (id <= 10000 + maxOff)) return s.lengthWearOffsets().getOrDefault(id - 10000, 0.0d);
        if (has5 && (id >= 11001) && (id <= 11000 + maxOff)) {
            ToolSpec spec = s.toolTable().get(id - 11000);
            return (spec != null) ? spec.lengthOffset() : 0.0d;
        }
        if (mem == ToolOffsetMemory.MEMORY_C) {
            if ((id >= 2401) && (id <= 2600)) return s.radiusWearOffsets().getOrDefault(id - 2400, 0.0d);
            if ((id >= 2601) && (id <= 2800)) {
                int num = id - 2600;
                Double exact = s.radiusGeomOffsets().get(num);
                if (exact != null) return exact;
                ToolSpec spec = s.toolTable().get(num);
                return (spec != null) ? spec.diameter() * 0.5d : 0.0d;
            }
            if (has5 && (id >= 12001) && (id <= 12000 + maxOff)) return s.radiusWearOffsets().getOrDefault(id - 12000, 0.0d);
            if (has5 && (id >= 13001) && (id <= 13000 + maxOff)) {
                int num = id - 13000;
                Double exact = s.radiusGeomOffsets().get(num);
                if (exact != null) return exact;
                ToolSpec spec = s.toolTable().get(num);
                return (spec != null) ? spec.diameter() * 0.5d : 0.0d;
            }
        }
        return null;
    }

    static boolean writeSystem(MachineState s, int id, double value) {
        SystemVariableProfile profile = s.systemVariableProfile();
        ToolOffsetMemory mem = s.toolOffsetMemory();

        if (writeToolOffset(s, profile, mem, id, value)) {
            return true;
        }
        if (id == 3000) {
            s.setAlarm(3000, "Macro alarm #3000=" + value);
            return true;
        }
        if (id == 3001) {
            s.systemOverrides().put(3001, value - s.elapsedTimeSec() * 1000.0d);
            return true;
        }
        if (id == 3002) {
            s.systemOverrides().put(3002, value - s.elapsedTimeSec() / 3600.0d);
            return true;
        }
        if (id == 3006) {
            if (value > 0.0d) {
                s.setStatus(MachineState.ControllerStatus.PAUSE);
            }
            return true;
        }
        if (id == 3901) {
            s.setPartsMachined((int) Math.max(0.0d, Math.rint(value)));
            return true;
        }
        if (id == 3902) {
            s.setPartsRequired((int) Math.max(0.0d, Math.rint(value)));
            return true;
        }
        if ((id >= 5201) && (id <= 5204)) {
            s.setG92Offset(s.axisNameByIndex(id - 5200), value);
            return true;
        }
        if ((id >= 5221) && (id <= 5324)) {
            int offset = id - 5221;
            int csIdx = offset / 20;
            int axisIdx = (offset % 20) + 1;
            if ((csIdx >= 0) && (csIdx < 6) && (axisIdx >= 1) && (axisIdx <= 4)) {
                String cs = "G" + (54 + csIdx);
                s.setWorkOffset(cs, s.axisNameByIndex(axisIdx), value);
                return true;
            }
        }
        int maxExt = maxExtWorkOffsets(profile);
        if ((maxExt >= 48) && (id >= 7001) && (id <= 7960)) {
            int offset = id - 7001;
            int p = (offset / 20) + 1;
            int axisIdx = (offset % 20) + 1;
            if ((p >= 1) && (p <= 48) && (axisIdx >= 1) && (axisIdx <= 4)) {
                s.setExtWorkOffset(p, s.axisNameByIndex(axisIdx), value);
                return true;
            }
        }
        if ((maxExt >= 300) && (id >= 14001) && (id <= 20000)) {
            int offset = id - 14001;
            int p = (offset / 20) + 1;
            int axisIdx = (offset % 20) + 1;
            if ((p >= 1) && (p <= 300) && (axisIdx >= 1) && (axisIdx <= 4)) {
                s.setExtWorkOffset(p, s.axisNameByIndex(axisIdx), value);
                return true;
            }
        }
        return false;
    }

    private static boolean writeToolOffset(MachineState s, SystemVariableProfile profile, ToolOffsetMemory mem,
            int id, double value) {
        if (profile == SystemVariableProfile.STANDARD) {
            if ((id >= 2001) && (id <= 2099)) {
                setToolLength(s, id - 2000, value);
                return true;
            }
            return false;
        }

        int maxOff = maxToolOffsets(profile);
        boolean has5 = supportsFiveDigitToolOffsets(profile);

        if (isLatheProfile(profile)) {
            if ((id >= 2001) && (id <= 2099)) { s.latheXWearOffsets().put(id - 2000, value); return true; }
            if ((id >= 2101) && (id <= 2199)) { s.lengthWearOffsets().put(id - 2100, value); return true; }
            if ((id >= 2201) && (id <= 2299)) { s.radiusWearOffsets().put(id - 2200, value); return true; }
            if ((id >= 2301) && (id <= 2399)) { s.latheTipDirections().put(id - 2300, (int) Math.rint(value)); return true; }
            if ((id >= 2701) && (id <= 2799)) { s.latheXGeomOffsets().put(id - 2700, value); return true; }
            if ((id >= 2801) && (id <= 2899)) { setToolLength(s, id - 2800, value); return true; }
            if ((id >= 2901) && (id <= 2999)) { setToolRadius(s, id - 2900, value); return true; }
            if (has5) {
                if ((id >= 10001) && (id <= 10000 + maxOff)) { s.latheXWearOffsets().put(id - 10000, value); return true; }
                if ((id >= 11001) && (id <= 11000 + maxOff)) { s.lengthWearOffsets().put(id - 11000, value); return true; }
                if ((id >= 12001) && (id <= 12000 + maxOff)) { s.radiusWearOffsets().put(id - 12000, value); return true; }
                if ((id >= 13001) && (id <= 13000 + maxOff)) { s.latheTipDirections().put(id - 13000, (int) Math.rint(value)); return true; }
                if ((id >= 15001) && (id <= 15000 + maxOff)) { s.latheXGeomOffsets().put(id - 15000, value); return true; }
                if ((id >= 16001) && (id <= 16000 + maxOff)) { setToolLength(s, id - 16000, value); return true; }
                if ((id >= 17001) && (id <= 17000 + maxOff)) { setToolRadius(s, id - 17000, value); return true; }
            }
            return false;
        }

        if (mem == ToolOffsetMemory.MEMORY_A) {
            if ((id >= 2001) && (id <= 2200)) { setToolLength(s, id - 2000, value); return true; }
            if (has5 && (id >= 10001) && (id <= 10000 + maxOff)) { setToolLength(s, id - 10000, value); return true; }
            return false;
        }
        if ((id >= 2001) && (id <= 2200)) { s.lengthWearOffsets().put(id - 2000, value); return true; }
        if ((id >= 2201) && (id <= 2400)) { setToolLength(s, id - 2200, value); return true; }
        if (has5 && (id >= 10001) && (id <= 10000 + maxOff)) { s.lengthWearOffsets().put(id - 10000, value); return true; }
        if (has5 && (id >= 11001) && (id <= 11000 + maxOff)) { setToolLength(s, id - 11000, value); return true; }
        if (mem == ToolOffsetMemory.MEMORY_C) {
            if ((id >= 2401) && (id <= 2600)) { s.radiusWearOffsets().put(id - 2400, value); return true; }
            if ((id >= 2601) && (id <= 2800)) { setToolRadius(s, id - 2600, value); return true; }
            if (has5 && (id >= 12001) && (id <= 12000 + maxOff)) { s.radiusWearOffsets().put(id - 12000, value); return true; }
            if (has5 && (id >= 13001) && (id <= 13000 + maxOff)) { setToolRadius(s, id - 13000, value); return true; }
        }
        return false;
    }

    private static void setToolLength(MachineState s, int toolNum, double value) {
        ToolSpec existing = s.toolTable().get(toolNum);
        if (existing != null) {
            s.toolTable().put(toolNum, existing.withLengthOffset(value));
        } else {
            s.toolTable().put(toolNum, new ToolSpec(value, 0.0d, ""));
        }
    }

    private static void setToolRadius(MachineState s, int toolNum, double radius) {
        s.radiusGeomOffsets().put(toolNum, radius);
        if (radius < 0.0d) {
            return;
        }
        double dia = radius * 2.0d;
        ToolSpec existing = s.toolTable().get(toolNum);
        if (existing != null) {
            double clampedCorner = Math.min(existing.cornerRadius(), radius);
            s.toolTable().put(toolNum, new ToolSpec(
                    existing.lengthOffset(), dia, existing.description(), existing.type(),
                    existing.tipAngleDeg(), existing.fluteLength(), clampedCorner,
                    existing.flutes(), existing.shankDiameter(), existing.overallLength(),
                    existing.color()));
        } else {
            s.toolTable().put(toolNum, new ToolSpec(0.0d, dia, ""));
        }
    }

    static Map<Integer, Double> collectSystemVariables(MachineState s) {
        SystemVariableProfile profile = s.systemVariableProfile();
        ToolOffsetMemory mem = s.toolOffsetMemory();
        Map<Integer, Double> sys = new TreeMap<>();
        int[] coreIds = {
            3001, 3002,
            3901, 3902,
            4001, 4002, 4003, 4006, 4007, 4008, 4009, 4010, 4014,
            4107, 4109, 4111, 4113, 4114, 4115, 4119, 4120, 4130,
            5001, 5002, 5003, 5004,
            5021, 5022, 5023, 5024,
            5081, 5082, 5083, 5084,
            5201, 5202, 5203, 5204,
            5221, 5222, 5223, 5224,
            5241, 5242, 5243, 5244
        };
        for (int id : coreIds) {
            sys.put(id, readSystem(s, id));
        }
        if (supportsMemoryTypeVar(profile)) {
            sys.put(3980, (double) mem.code());
        }
        if (supportsExecutingModal(profile)) {
            sys.put(4201, readSystem(s, 4201));
            sys.put(4203, readSystem(s, 4203));
            sys.put(4214, readSystem(s, 4214));
            sys.put(4320, readSystem(s, 4320));
        }
        int active = s.activeTool();
        if (active > 0) {
            if (isLatheProfile(profile)) {
                sys.put(2000 + active, readSystem(s, 2000 + active));
                sys.put(2100 + active, readSystem(s, 2100 + active));
                sys.put(2700 + active, readSystem(s, 2700 + active));
                sys.put(2800 + active, readSystem(s, 2800 + active));
            } else if (profile == SystemVariableProfile.STANDARD || mem == ToolOffsetMemory.MEMORY_A) {
                sys.put(2000 + active, readSystem(s, 2000 + active));
            } else {
                sys.put(2000 + active, readSystem(s, 2000 + active));
                sys.put(2200 + active, readSystem(s, 2200 + active));
                if (mem == ToolOffsetMemory.MEMORY_C) {
                    sys.put(2400 + active, readSystem(s, 2400 + active));
                    sys.put(2600 + active, readSystem(s, 2600 + active));
                }
            }
        }
        int extP = s.activeExtWorkP();
        if (extP > 0 && extP <= maxExtWorkOffsets(profile)) {
            int base = (maxExtWorkOffsets(profile) >= 300 && extP > 48) ? (14001 + (extP - 1) * 20) : (7001 + (extP - 1) * 20);
            sys.put(base, readSystem(s, base));
            sys.put(base + 1, readSystem(s, base + 1));
            sys.put(base + 2, readSystem(s, base + 2));
        }
        for (Map.Entry<Integer, Double> entry : s.systemOverrides().entrySet()) {
            sys.putIfAbsent(entry.getKey(), entry.getValue());
        }
        return sys;
    }

    public static String variableName(SystemVariableProfile profile, ToolOffsetMemory mem,
            List<String> axes, int id) {
        SystemVariableProfile p = (profile != null) ? profile : SystemVariableProfile.STANDARD;
        ToolOffsetMemory m = (mem != null) ? mem : defaultMemoryFor(p);

        String toolName = describeToolVar(p, m, id);
        if (toolName != null) {
            return toolName;
        }
        if ((id >= 5221) && (id <= 5324)) {
            int offset = id - 5221;
            int csIdx = offset / 20;
            int axisIdx = (offset % 20) + 1;
            if ((csIdx >= 0) && (csIdx < 6) && (axisIdx >= 1) && (axisIdx <= 4)) {
                return "G" + (54 + csIdx) + " Offset " + axisAt(axes, axisIdx);
            }
        }
        if ((maxExtWorkOffsets(p) >= 48) && (id >= 7001) && (id <= 7960)) {
            int offset = id - 7001;
            int extP = (offset / 20) + 1;
            int axisIdx = (offset % 20) + 1;
            if ((extP >= 1) && (extP <= 48) && (axisIdx >= 1) && (axisIdx <= 4)) {
                return "G54.1 P" + extP + " Offset " + axisAt(axes, axisIdx);
            }
        }
        if ((maxExtWorkOffsets(p) >= 300) && (id >= 14001) && (id <= 20000)) {
            int offset = id - 14001;
            int extP = (offset / 20) + 1;
            int axisIdx = (offset % 20) + 1;
            if ((extP >= 1) && (extP <= 300) && (axisIdx >= 1) && (axisIdx <= 4)) {
                return "G54.1 P" + extP + " Offset " + axisAt(axes, axisIdx);
            }
        }
        if (supportsExecutingModal(p) && (id >= 4201) && (id <= 4330)) {
            return "Executing " + coreName(axes, id - 200);
        }
        return coreName(axes, id);
    }

    private static String describeToolVar(SystemVariableProfile p, ToolOffsetMemory m, int id) {
        if (p == SystemVariableProfile.STANDARD) {
            if ((id >= 2001) && (id <= 2099)) return "Tool Length Offset H" + (id - 2000);
            return null;
        }
        int maxOff = maxToolOffsets(p);
        boolean has5 = supportsFiveDigitToolOffsets(p);
        if (isLatheProfile(p)) {
            if ((id >= 2001) && (id <= 2099)) return "Lathe X Wear T" + (id - 2000);
            if ((id >= 2101) && (id <= 2199)) return "Lathe Z Wear T" + (id - 2100);
            if ((id >= 2201) && (id <= 2299)) return "Lathe Nose R Wear T" + (id - 2200);
            if ((id >= 2301) && (id <= 2399)) return "Lathe Tip Dir T" + (id - 2300);
            if ((id >= 2701) && (id <= 2799)) return "Lathe X Geometry T" + (id - 2700);
            if ((id >= 2801) && (id <= 2899)) return "Lathe Z Geometry T" + (id - 2800);
            if ((id >= 2901) && (id <= 2999)) return "Lathe Nose R Geometry T" + (id - 2900);
            if (has5) {
                if ((id >= 10001) && (id <= 10000 + maxOff)) return "Lathe X Wear T" + (id - 10000);
                if ((id >= 11001) && (id <= 11000 + maxOff)) return "Lathe Z Wear T" + (id - 11000);
                if ((id >= 12001) && (id <= 12000 + maxOff)) return "Lathe Nose R Wear T" + (id - 12000);
                if ((id >= 13001) && (id <= 13000 + maxOff)) return "Lathe Tip Dir T" + (id - 13000);
                if ((id >= 15001) && (id <= 15000 + maxOff)) return "Lathe X Geometry T" + (id - 15000);
                if ((id >= 16001) && (id <= 16000 + maxOff)) return "Lathe Z Geometry T" + (id - 16000);
                if ((id >= 17001) && (id <= 17000 + maxOff)) return "Lathe Nose R Geometry T" + (id - 17000);
            }
            return null;
        }
        if (m == ToolOffsetMemory.MEMORY_A) {
            if ((id >= 2001) && (id <= 2200)) return "Tool Offset (Mem A) H" + (id - 2000);
            if (has5 && (id >= 10001) && (id <= 10000 + maxOff)) return "Tool Offset (Mem A) H" + (id - 10000);
            return null;
        }
        if ((id >= 2001) && (id <= 2200)) return "Length Wear H" + (id - 2000);
        if ((id >= 2201) && (id <= 2400)) return "Length Geometry H" + (id - 2200);
        if (has5 && (id >= 10001) && (id <= 10000 + maxOff)) return "Length Wear H" + (id - 10000);
        if (has5 && (id >= 11001) && (id <= 11000 + maxOff)) return "Length Geometry H" + (id - 11000);
        if (m == ToolOffsetMemory.MEMORY_C) {
            if ((id >= 2401) && (id <= 2600)) return "Radius Wear D" + (id - 2400);
            if ((id >= 2601) && (id <= 2800)) return "Radius Geometry D" + (id - 2600);
            if (has5 && (id >= 12001) && (id <= 12000 + maxOff)) return "Radius Wear D" + (id - 12000);
            if (has5 && (id >= 13001) && (id <= 13000 + maxOff)) return "Radius Geometry D" + (id - 13000);
        }
        return null;
    }

    private static String coreName(List<String> axes, int id) {
        return switch (id) {
            case 3000 -> "Macro Alarm";
            case 3001 -> "Timer (ms)";
            case 3002 -> "Timer (hr)";
            case 3003 -> "Single Block/Wait Control";
            case 3004 -> "Feed Hold/Override Suppress";
            case 3006 -> "Program Stop with Message";
            case 3011 -> "Date (YYYYMMDD)";
            case 3012 -> "Time (HHMMSS)";
            case 3901 -> "Parts Machined";
            case 3902 -> "Parts Required";
            case 3980 -> "Tool Offset Memory Type (0=A,1=B,2=C)";
            case 4001 -> "Motion Mode (G0-G3)";
            case 4002 -> "Plane (G17-G19)";
            case 4003 -> "Distance Mode (G90/G91)";
            case 4006 -> "Units (G20/G21)";
            case 4007 -> "Cutter Comp (G40-G42)";
            case 4008 -> "Tool Length Comp (G43/G49)";
            case 4009 -> "Canned Cycle (G73-G85)";
            case 4010 -> "Canned Retract (G98/G99)";
            case 4014 -> "Work CS (G54-G59/G54.1)";
            case 4107 -> "Cutter Comp D";
            case 4109 -> "Feed Rate (mm/min)";
            case 4111 -> "Tool Length H";
            case 4113 -> "Last M-Code";
            case 4114 -> "Sequence N";
            case 4115 -> "Program O";
            case 4119 -> "Spindle Speed (RPM)";
            case 4120 -> "Active Tool T";
            case 4130 -> "Extended Work CS P";
            case 5001, 5041 -> "Work Pos " + axisAt(axes, 1);
            case 5002, 5042 -> "Work Pos " + axisAt(axes, 2);
            case 5003, 5043 -> "Work Pos " + axisAt(axes, 3);
            case 5004, 5044 -> "Work Pos " + axisAt(axes, 4);
            case 5021 -> "Machine Pos " + axisAt(axes, 1);
            case 5022 -> "Machine Pos " + axisAt(axes, 2);
            case 5023 -> "Machine Pos " + axisAt(axes, 3);
            case 5024 -> "Machine Pos " + axisAt(axes, 4);
            case 5061 -> "Skip Pos " + axisAt(axes, 1);
            case 5062 -> "Skip Pos " + axisAt(axes, 2);
            case 5063 -> "Skip Pos " + axisAt(axes, 3);
            case 5064 -> "Skip Pos " + axisAt(axes, 4);
            case 5081 -> "Tool Offset Vec " + axisAt(axes, 1);
            case 5082 -> "Tool Offset Vec " + axisAt(axes, 2);
            case 5083 -> "Tool Offset Vec " + axisAt(axes, 3);
            case 5084 -> "Tool Offset Vec " + axisAt(axes, 4);
            case 5201 -> "G92/Ext Offset " + axisAt(axes, 1);
            case 5202 -> "G92/Ext Offset " + axisAt(axes, 2);
            case 5203 -> "G92/Ext Offset " + axisAt(axes, 3);
            case 5204 -> "G92/Ext Offset " + axisAt(axes, 4);
            default -> "System #" + id;
        };
    }

    static String axisAt(List<String> axes, int idx) {
        if ((axes != null) && (idx >= 1) && (idx <= axes.size())) {
            return axes.get(idx - 1);
        }
        return switch (idx) {
            case 1 -> "X";
            case 2 -> "Y";
            case 3 -> "Z";
            default -> "A";
        };
    }
}
