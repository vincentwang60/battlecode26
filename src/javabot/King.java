package javabot;

import battlecode.common.*;
import java.util.*;

public class King implements RobotPlayer.Unit {
    private static final int[][] SPAWN_OFFSETS = {{-2,0},{-1,-1},{-1,0},{-1,1},{0,-2},{0,-1},{0,1},{0,2},{1,-1},{1,0},{1,1},{2,0}};
    static final int BABY_DEATH_TIMEOUT = 50, MAX_BABIES = 15, WAYPOINT_STEP = 7;
    private RobotController rc;
    private List<MapLocation> allWaypoints;
    private Set<MapLocation> scouting = new HashSet<>();
    private Map<Integer, MapLocation> scoutWaypoint = new HashMap<>();
    private Map<Integer, List<MapLocation>> scoutReports = new HashMap<>();
    private Map<Integer, Integer> babyLastSeen = new HashMap<>();
    private Set<MapLocation> knownMines = new HashSet<>();
    private List<Integer> squeakQueue = new ArrayList<>();

    public King(RobotController rc) throws GameActionException {
        this.rc = rc;
        int maxOff = rc.getMapWidth() < rc.getMapHeight() ? rc.getMapWidth() / 2 : rc.getMapHeight() / 2;
        MapLocation start = rc.getLocation();
        this.allWaypoints = computeWaypoints(start.x, start.y, WAYPOINT_STEP, maxOff);
    }

    // Spiral outward from (sx,sy); step size and maxOff from map dimensions
    private List<MapLocation> computeWaypoints(int sx, int sy, int step, int maxOff) {
        List<MapLocation> coords = new ArrayList<>();
        int x = 0, y = 0, dx = 0, dy = -step, w = rc.getMapWidth(), h = rc.getMapHeight();
        while (Math.abs(x) < maxOff + step && Math.abs(y) < maxOff + step) {
            int gx = sx + x, gy = sy + y;
            if ((x != 0 || y != 0) && gx >= 0 && gx < w && gy >= 0 && gy < h && Math.abs(x) <= maxOff && Math.abs(y) <= maxOff)
                coords.add(new MapLocation(gx, gy));
            if (x == y || (x < 0 && x == -y) || (x > 0 && x == step - y)) { int t = dx; dx = -dy; dy = t; }
            x += dx; y += dy;
        }
        return coords;
    }

    private MapLocation getWaypoint() {
        for (MapLocation wp : allWaypoints) if (!scouting.contains(wp)) return wp;
        return null;
    }

    private boolean shouldScout() { return allWaypoints.size() - scouting.size() > 0 && knownMines.size() < 4; }

    private Integer trySpawnBaby() throws GameActionException {
        MapLocation here = rc.getLocation();
        for (int[] off : SPAWN_OFFSETS) {
            MapLocation loc = here.translate(off[0], off[1]);
            if (rc.canBuildRat(loc)) { rc.buildRat(loc); RobotInfo info = rc.senseRobotAtLocation(loc); babyLastSeen.put(info.getID(), rc.getRoundNum()); return info.getID(); }
        }
        return null;
    }

    private boolean assignNewScout(int scoutId) {
        MapLocation wp = getWaypoint();
        if (wp == null) return false;
        scouting.add(wp); scoutWaypoint.put(scoutId, wp); babyLastSeen.put(scoutId, rc.getRoundNum());
        return true;
    }

    private void queueAssignment(int scoutId) { MapLocation wp = scoutWaypoint.get(scoutId); squeakQueue.add(scoutId * 3601 + wp.x * 60 + wp.y); }

    private void checkDeadBabies() throws GameActionException {
        int now = rc.getRoundNum();
        for (RobotInfo b : rc.senseNearbyRobots()) babyLastSeen.put(b.getID(), now);
        List<Integer> dead = new ArrayList<>();
        for (Map.Entry<Integer, Integer> e : babyLastSeen.entrySet()) if (now - e.getValue() >= BABY_DEATH_TIMEOUT) dead.add(e.getKey());
        for (Integer id : dead) { MapLocation wp = scoutWaypoint.remove(id); if (wp != null) scouting.remove(wp); scoutReports.remove(id); babyLastSeen.remove(id); }
    }

    // bytes<0: scout finished waypoint → store mines to shared array, free waypoint, maybe reassign; else: mine coord (x*60+y)
    private void processReports() throws GameActionException {
        int now = rc.getRoundNum();
        for (Message msg : rc.readSqueaks(now - 1)) {
            int scoutId = msg.getSenderID();
            if (msg.getBytes() < 0) {
                MapLocation waypoint = new MapLocation((-msg.getBytes()) / 60, (-msg.getBytes()) % 60);
                rc.setIndicatorString("King: Scout " + scoutId + " reported " + waypoint);
                List<MapLocation> mines = scoutReports.remove(scoutId);
                if (mines != null) for (MapLocation m : mines)
                    if (!knownMines.contains(m) && knownMines.size() < 4) { int idx = knownMines.size(); rc.writeSharedArray(idx * 2, m.x); rc.writeSharedArray(idx * 2 + 1, m.y); rc.writeSharedArray(8, knownMines.size() + 1); knownMines.add(m); }
                allWaypoints.remove(waypoint); scouting.remove(waypoint); scoutWaypoint.remove(scoutId);
                if (shouldScout() && assignNewScout(scoutId)) queueAssignment(scoutId);
            } else {
                scoutReports.computeIfAbsent(scoutId, k -> new ArrayList<>()).add(new MapLocation(msg.getBytes() / 60, msg.getBytes() % 60));
            }
        }
    }

    @Override
    public void turn() throws GameActionException {
        processReports(); checkDeadBabies();
        if (rc.getRoundNum() == 400) { rc.resign(); return; }
        // Send at most one assignment per turn, else try to spawn up to MAX_BABIES
        if (!squeakQueue.isEmpty()) { int msg = squeakQueue.remove(0); rc.setIndicatorString("KING: Assign " + (msg / 3601) + " | B:" + babyLastSeen.size() + "/" + MAX_BABIES); rc.squeak(msg); return; }
        if (babyLastSeen.size() < MAX_BABIES) {
            rc.setIndicatorString("KING: Spawning | B:" + babyLastSeen.size() + "/" + MAX_BABIES);
            Integer newId = trySpawnBaby();
            if (newId != null && shouldScout() && assignNewScout(newId)) queueAssignment(newId);
        }
    }
}
