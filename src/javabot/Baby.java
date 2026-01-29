package javabot;

import battlecode.common.*;
import java.util.*;

public class Baby implements RobotPlayer.Unit {
    static final int WORKER_TIMEOUT = 5;
    protected RobotController rc;
    protected MapLocation spawnLoc, target;
    protected boolean returning, sensingAtWaypoint, reporting, targetOnDirt;
    protected String wallFollowDirection;
    protected List<VisitRecord> coordVisits = new ArrayList<>();
    protected int idleCount, assignmentRound, currentMineIndex, stuckCount;
    protected List<Direction> sensingDirections = new ArrayList<>();
    protected Set<MapLocation> foundMines = new HashSet<>();
    protected enum BabyType { BABY, WORKER, SCOUT }
    protected BabyType type = BabyType.BABY;
    protected Random rng;

    private static class VisitRecord {
        int round, x, y;
        VisitRecord(int round, int x, int y) { this.round = round; this.x = x; this.y = y; }
    }

    public Baby(RobotController rc) {
        this.rc = rc;
        this.rng = new Random(rc.getID());
        this.wallFollowDirection = rng.nextBoolean() ? "left" : "right";
    }

    @Override
    public void turn() throws GameActionException {
        // Baby: wait for assignment message → Scout, or timeout → Worker
        if (type == BabyType.BABY) {
            if (listenForMessages()) { type = BabyType.SCOUT; rc.setIndicatorString("Spawn Scout->" + target); turn(); return; }
            idleCount++;
            if (idleCount >= WORKER_TIMEOUT) { rc.setIndicatorString("Spawn Timeout->Worker"); type = BabyType.WORKER; turn(); }
        } else if (type == BabyType.WORKER) workerTurn();
        else if (type == BabyType.SCOUT) scoutTurn();
    }

    // Priority: find king → return cheese → go to sensed cheese → go to shared-array mines
    protected void workerTurn() throws GameActionException {
        if (spawnLoc == null) { lookForKing(); }
        if (rc.getRawCheese() > 0) {
            rc.setIndicatorString("Worker: Returning cheese to king " + spawnLoc);
            navigate(spawnLoc, 3);
            if (rc.canTransferCheese(spawnLoc, rc.getRawCheese())) { rc.transferCheese(spawnLoc, rc.getRawCheese()); }
            else if (rc.isTurningReady()) { rc.turn(rc.getDirection().rotateLeft()); }
            return;
        }
        if (target == null) senseCheese();
        if (target != null) {
            rc.setIndicatorString("Worker: ->cheese @" + target);
            navigate(target, 1);
            if (targetOnDirt && rc.canRemoveDirt(target)) { rc.removeDirt(target); targetOnDirt = false; return; }
            if (rc.canPickUpCheese(target)) { rc.pickUpCheese(target); target = null; targetOnDirt = false; coordVisits.clear(); return; }
            if (rc.canSenseLocation(target) && rc.senseMapInfo(target).getCheeseAmount() == 0) { target = null; targetOnDirt = false; coordVisits.clear(); return; }
            return;
        }
        List<MapLocation> mines = getMinesFromSharedArray();
        if (mines.isEmpty()) { rc.setIndicatorString("Worker: No mines known"); return; }
        MapLocation mine = mines.get(currentMineIndex % mines.size());
        rc.setIndicatorString("Worker: -> mine" + currentMineIndex + " " + mine);
        if (navigate(mine, 1)) { currentMineIndex = (currentMineIndex + 1) % mines.size(); coordVisits.clear(); }
    }

    protected void scoutTurn() throws GameActionException {
        if (idleCount >= WORKER_TIMEOUT) { rc.setIndicatorString("No Reassign->Worker"); type = BabyType.WORKER; return; }
        if (target == null) {
            rc.setIndicatorString("SCOUT: Waiting for assignment");
            idleCount++;
            if (listenForMessages()) idleCount = 0;
        }
        // Record any new cheese mines we see (not in shared array or already found)
        Set<MapLocation> known = new HashSet<>(getMinesFromSharedArray());
        for (MapInfo info : rc.senseNearbyMapInfos()) {
            MapLocation m = info.getMapLocation();
            if (info.hasCheeseMine() && !foundMines.contains(m) && !known.contains(m)) foundMines.add(m);
        }
        if (target != null) {
            MapLocation navTarget = returning ? spawnLoc : target;
            if (returning && navTarget == null) { lookForKing(); if (spawnLoc == null) { rc.setIndicatorString("SCOUT: Looking for king"); return; } navTarget = spawnLoc; }
            if (navTarget == null) { rc.setIndicatorString("SCOUT: No target"); return; }
            rc.setIndicatorString(returning ? "Returning->" + navTarget : "Scouting->" + navTarget);
            if (!returning && rc.getRoundNum() - assignmentRound >= 40) { returning = true; coordVisits.clear(); return; }
            if (navigate(navTarget, returning ? 4 : 2)) {
                if (returning) reporting = true;
                else if (!sensingAtWaypoint) { sensingAtWaypoint = true; sensingDirections = new ArrayList<>(Arrays.asList(Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST)); }
            }
            if (reporting) { rc.setIndicatorString("SCOUT: Reporting (" + foundMines.size() + " mines) " + target); reportHome(); return; }
            if (sensingAtWaypoint) { rc.setIndicatorString("SCOUT: Sensing @ waypoint " + target); senseNESW(); coordVisits.clear(); return; }
        }
    }

    // Coords visited more than once in last 10 rounds (avoid oscillation)
    protected Set<MapLocation> getRepeatVisits() {
        int cutoff = rc.getRoundNum() - 20;
        coordVisits.removeIf(v -> v.round <= cutoff);
        Map<String, Integer> counts = new HashMap<>();
        for (VisitRecord v : coordVisits) counts.merge(v.x + "," + v.y, 1, Integer::sum);
        Set<MapLocation> repeats = new HashSet<>();
        for (Map.Entry<String, Integer> e : counts.entrySet())
            if (e.getValue() > 1) { String[] p = e.getKey().split(","); repeats.add(new MapLocation(Integer.parseInt(p[0]), Integer.parseInt(p[1]))); }
        return repeats;
    }

    protected boolean navigate(MapLocation dest, int tolerance) throws GameActionException {
        if (dest == null || !rc.isMovementReady()) return false;
        MapLocation myLoc = rc.getLocation();
        coordVisits.add(new VisitRecord(rc.getRoundNum(), myLoc.x, myLoc.y));
        if (myLoc.distanceSquaredTo(dest) <= tolerance * tolerance) return true;
        Set<MapLocation> repeatVisits = getRepeatVisits();
        Direction targetDir = myLoc.directionTo(dest);
        MapLocation forward = myLoc.add(targetDir);
        
        // Direct move toward dest if tile not in repeat-visits; only move when already facing
        if (rc.canMove(targetDir) && !repeatVisits.stream().anyMatch(loc -> loc.x == forward.x && loc.y == forward.y)) {
            stuckCount = 0;
            if (rc.getDirection() != targetDir && rc.isTurningReady()) rc.turn(targetDir);
            if (rc.getDirection() == targetDir) rc.move(targetDir);
            return false;
        }
        // Else wall-follow: try current dir then rotate left/right up to 5 times
        Direction current = rc.getDirection();
        for (int i = 0; i < 5; i++) {
            MapLocation next = myLoc.add(current);
            if (rc.canMove(current) && !repeatVisits.stream().anyMatch(loc -> loc.x == next.x && loc.y == next.y)) {
                stuckCount = 0;
                if (rc.isTurningReady()) rc.turn(current);
                rc.move(current);
                return false;
            }
            current = wallFollowDirection.equals("left") ? current.rotateLeft() : current.rotateRight();
        }
        stuckCount++;
        if (stuckCount >= 2) {
            wallFollowDirection = wallFollowDirection.equals("left") ? "right" : "left";
            coordVisits.clear();
            stuckCount = 0;
        }
        return false;
    }

    // Message format: scoutId*3601 + waypointX*60 + waypointY; we're adjacent to king so set spawnLoc via lookForKing
    protected boolean listenForMessages() throws GameActionException {
        for (Message msg : rc.readSqueaks(rc.getRoundNum())) {
            if (msg.getBytes() / 3601 == rc.getID()) {
                int p = msg.getBytes() % 3601;
                target = new MapLocation(p / 60, p % 60);
                returning = false; coordVisits.clear(); assignmentRound = rc.getRoundNum(); foundMines.clear(); reporting = false;
                lookForKing();
                return true;
            }
        }
        return false;
    }

    protected List<MapLocation> getMinesFromSharedArray() throws GameActionException {
        int n = rc.readSharedArray(8);
        List<MapLocation> mines = new ArrayList<>();
        for (int i = 0; i < n; i++) mines.add(new MapLocation(rc.readSharedArray(i * 2), rc.readSharedArray(i * 2 + 1)));
        return mines;
    }

    protected void lookForKing() throws GameActionException {
        for (RobotInfo info : rc.senseNearbyRobots())
            if (info.getType() == UnitType.RAT_KING) { spawnLoc = info.getLocation(); return; }
        rc.setIndicatorString("Worker: Looking for king");
        if (rc.canTurn(rc.getDirection().rotateLeft())) rc.turn(rc.getDirection().rotateLeft());
    }

    // One sense call; build passable set then find closest cheese (passable or dirt with ≥1 passable neighbor in set)
    protected void senseCheese() throws GameActionException {
        MapInfo[] infos = rc.senseNearbyMapInfos();
        Set<MapLocation> passable = new HashSet<>();
        for (MapInfo info : infos) if (info.isPassable()) passable.add(info.getMapLocation());
        MapLocation myLoc = rc.getLocation(), closest = null;
        boolean closestOnDirt = false;
        int best = Integer.MAX_VALUE;
        for (MapInfo info : infos) {
            if (info.getCheeseAmount() == 0) continue;
            MapLocation loc = info.getMapLocation();
            int d = myLoc.distanceSquaredTo(loc);
            if (d >= best) continue;
            if (info.isPassable()) { best = d; closest = loc; closestOnDirt = false; continue; }
            boolean hasPassableNeighbor = false;
            for (Direction dir : Direction.values())
                if (passable.contains(loc.add(dir))) { hasPassableNeighbor = true; break; }
            if (hasPassableNeighbor) { best = d; closest = loc; closestOnDirt = true; }
        }
        target = closest;
        targetOnDirt = closestOnDirt;
    }

    // Squeak one mine (x*60+y) or done: negative waypoint; then clear target/returning/reporting
    protected void reportHome() throws GameActionException {
        if (!foundMines.isEmpty()) { MapLocation m = foundMines.iterator().next(); foundMines.remove(m); rc.squeak(m.x * 60 + m.y); }
        else { rc.squeak(-(target.x * 60 + target.y)); target = null; returning = false; reporting = false; }
    }

    protected void senseNESW() throws GameActionException {
        if (rc.getTurningCooldownTurns() > 0) return;
        if (!sensingDirections.isEmpty()) {
            Direction d = sensingDirections.remove(0);
            if (rc.getDirection() != d && rc.isTurningReady() && rc.canTurn(d)) rc.turn(d);
        } else { sensingAtWaypoint = false; returning = true; }
    }
}
