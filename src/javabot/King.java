package javabot;

import battlecode.common.*;
import java.util.*;

public class King implements RobotPlayer.Unit {
    // 5x5 around king center minus 3x3 (king body), exclude 4 corners
    private static final int[][] SPAWN_OFFSETS = {{-2,-1},{-2,0},{-2,1},{-1,-2},{-1,2},{0,-2},{0,2},{1,-2},{1,2},{2,-1},{2,0},{2,1}};
    static final int BABY_DEATH_TIMEOUT = 50, MAX_BABIES = 15, WAYPOINT_STEP = 7;
    private static final int ATTACK_FREQ = 50;
    private static final int CAT_ATTACK_TARGET_X = 11, CAT_ATTACK_TARGET_Y = 12;
    private static final int ENEMY_KING_X = 13, ENEMY_KING_Y = 14;
    private RobotController rc;
    private List<MapLocation> allWaypoints;
    private Set<MapLocation> scouting = new HashSet<>();
    private Map<Integer, MapLocation> scoutWaypoint = new HashMap<>();
    private Map<Integer, List<MapLocation>> scoutReports = new HashMap<>();
    private Map<Integer, Integer> babyLastSeen = new HashMap<>();
    private Set<MapLocation> knownMines = new HashSet<>();
    private List<Integer> squeakQueue = new ArrayList<>();
    private int lastCatReportRound = -1;
    private MapLocation lastCatReportLoc = null;
    private MapLocation enemyKingLoc = null;
    private boolean shouldMountAttack = false;
    private boolean wasCooperation = true;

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

    private void resetWaypointsMaxOff60() {
        MapLocation c = rc.getLocation();
        allWaypoints = computeWaypoints(c.x, c.y, WAYPOINT_STEP, 60);
        scouting.clear();
        scoutWaypoint.clear();
    }

    private boolean shouldScout() { return allWaypoints.size() - scouting.size() > 0 && knownMines.size() < 4; }

    private Integer trySpawnBaby(boolean isWarrior) throws GameActionException {
        if (!isWarrior && babyLastSeen.size() >= MAX_BABIES) return null;
        MapLocation here = rc.getLocation();
        for (int[] off : SPAWN_OFFSETS) {
            MapLocation loc = here.translate(off[0], off[1]);
            if (rc.canBuildRat(loc)) {
                rc.buildRat(loc);
                RobotInfo info = rc.senseRobotAtLocation(loc);
                if (!isWarrior) babyLastSeen.put(info.getID(), rc.getRoundNum());
                return info.getID();
            }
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
        for (RobotInfo b : rc.senseNearbyRobots()) {
            babyLastSeen.put(b.getID(), now);
            if (b.getTeam() != rc.getTeam() && b.getType() == UnitType.RAT_KING) { enemyKingLoc = b.getLocation(); rc.writeSharedArray(ENEMY_KING_X, enemyKingLoc.x); rc.writeSharedArray(ENEMY_KING_Y, enemyKingLoc.y); }
        }
        List<Integer> dead = new ArrayList<>();
        for (Map.Entry<Integer, Integer> e : babyLastSeen.entrySet()) if (now - e.getValue() >= BABY_DEATH_TIMEOUT) dead.add(e.getKey());
        for (Integer id : dead) { MapLocation wp = scoutWaypoint.remove(id); if (wp != null) scouting.remove(wp); scoutReports.remove(id); babyLastSeen.remove(id); }
    }

    // bytes>=3601: scout finished waypoint (3601+encoded); bytes<0: cat report (-3601*round + 60*x+y); else: mine coord (x*60+y) <=3600
    private void processReports() throws GameActionException {
        int now = rc.getRoundNum();
        for (Message msg : rc.readSqueaks(now - 1)) {
            int bytes = msg.getBytes();
            if (bytes < 0) {
                int round = (-bytes + 3600) / 3601;
                int pos = bytes + 3601 * round;
                int x = pos / 60, y = pos % 60;
                if (round > lastCatReportRound) { lastCatReportRound = round; lastCatReportLoc = new MapLocation(x, y); }
                continue;
            }
            int scoutId = msg.getSenderID();
            if (bytes >= 3601) {
                int enc = bytes - 3601;
                MapLocation waypoint = new MapLocation(enc / 60, enc % 60);
                rc.setIndicatorString("King: Scout " + scoutId + " reported " + waypoint);
                List<MapLocation> mines = scoutReports.remove(scoutId);
                if (mines != null) for (MapLocation m : mines)
                    if (!knownMines.contains(m) && knownMines.size() < 4) { 
                        int idx = knownMines.size(); 
                        rc.writeSharedArray(idx * 2, m.x); 
                        rc.writeSharedArray(idx * 2 + 1, m.y); 
                        rc.writeSharedArray(8, knownMines.size() + 1); 
                        knownMines.add(m); 
                        rc.setIndicatorString("King: Discovered new mine at " + m);
                        System.out.println("King: Discovered new mine at " + m);
                    }
                allWaypoints.remove(waypoint); scouting.remove(waypoint); scoutWaypoint.remove(scoutId);
                if (shouldScout() && assignNewScout(scoutId)) queueAssignment(scoutId);
            } else {
                scoutReports.computeIfAbsent(scoutId, k -> new ArrayList<>()).add(new MapLocation(bytes / 60, bytes % 60));
            }
        }
    }

    @Override
    public void turn() throws GameActionException {
        processReports(); checkDeadBabies();
        int now = rc.getRoundNum();
        boolean coop = rc.isCooperation();
        if (!coop) {
            if (wasCooperation) { resetWaypointsMaxOff60(); wasCooperation = false; }
            if (now % 300 == 0 && enemyKingLoc == null) resetWaypointsMaxOff60();
        }
        wasCooperation = coop;
        if (lastCatReportLoc != null && now - lastCatReportRound > 100) { lastCatReportRound = -1; lastCatReportLoc = null; }
        if (now % ATTACK_FREQ == 0) shouldMountAttack = coop ? (lastCatReportLoc != null && rc.getGlobalCheese() > 500) : (enemyKingLoc != null);
        if (!squeakQueue.isEmpty()) { int msg = squeakQueue.remove(0); rc.setIndicatorString("KING: Assign " + (msg / 3601) + " | B:" + babyLastSeen.size() + "/" + MAX_BABIES); rc.squeak(msg); return; }
        MapLocation mountTarget = coop ? lastCatReportLoc : enemyKingLoc;
        if (now % ATTACK_FREQ <= 5 && shouldMountAttack && mountTarget != null) {
            if (now % ATTACK_FREQ == 5) {
                rc.squeak(Integer.MAX_VALUE - 1);
                rc.writeSharedArray(CAT_ATTACK_TARGET_X, mountTarget.x);
                rc.writeSharedArray(CAT_ATTACK_TARGET_Y, mountTarget.y);
                System.out.println("King: Attack mounted at " + mountTarget);
            }
            trySpawnBaby(true);
            return;
        }
        if (babyLastSeen.size() < MAX_BABIES) {
            rc.setIndicatorString("KING: Spawning | B:" + babyLastSeen.size() + "/" + MAX_BABIES);
            Integer newId = trySpawnBaby(false);
            if (newId != null && shouldScout() && assignNewScout(newId)) queueAssignment(newId);
        }
    }
}
