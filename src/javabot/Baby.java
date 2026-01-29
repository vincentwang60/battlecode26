package javabot;

import battlecode.common.*;
import java.util.*;

public class Baby implements RobotPlayer.Unit {
    static final int WORKER_TIMEOUT = 5;
    private static final int[] DX = {0,1,1,1,0,-1,-1,-1}, DY = {-1,-1,0,1,1,1,0,-1};
    private static final int ENCODE = 64;
    protected RobotController rc;
    protected MapLocation spawnLoc, target;
    protected boolean returning, sensingAtWaypoint, reporting, targetOnDirt;
    protected String wallFollowDirection;
    protected List<VisitRecord> coordVisits = new ArrayList<>();
    protected int idleCount, assignmentRound, currentMineIndex, stuckCount;
    protected List<Direction> sensingDirections = new ArrayList<>();
    protected Set<MapLocation> foundMines = new HashSet<>();
    protected int catReport = 0;
    protected boolean warriorPlaceTrap = true;
    protected MapLocation warriorAttackTarget = null;
    protected boolean warriorSpawnCoop;
    protected int warriorTurnsAtDestNoCat = 0;
    protected boolean warriorSpinning = false;
    protected int warriorSpinIndex = 0;
    protected boolean warriorSawTrapDuringSpin = false;
    private static final Direction[] SPIN_DIRS = { Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST };
    protected enum BabyType { BABY, WORKER, SCOUT, WARRIOR }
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
            if (listenForMessages()) {
                if (type == BabyType.SCOUT) { rc.setIndicatorString("Spawn Scout->" + target); turn(); return; }
                if (type == BabyType.WARRIOR) { warriorTurn(); return; }
            }
            idleCount++;
            if (idleCount >= WORKER_TIMEOUT) { rc.setIndicatorString("Spawn Timeout->Worker"); type = BabyType.WORKER; turn(); }
        } else if (type == BabyType.WORKER) workerTurn();
        else if (type == BabyType.SCOUT) scoutTurn();
        else if (type == BabyType.WARRIOR) warriorTurn();
    }

    // Priority: find king → return cheese → go to sensed cheese → go to shared-array mines
    protected void workerTurn() throws GameActionException {
        RobotInfo[] nearby = rc.senseNearbyRobots();
        for (RobotInfo info : nearby) {
            if (info.getType() == UnitType.CAT) {
                MapLocation loc = info.getLocation();
                catReport = -3601 * rc.getRoundNum() + (60 * loc.x + loc.y);
                break;
            }
        }
        if (spawnLoc == null) { lookForKing(); }
        if (rc.getRawCheese() > 0) {
            rc.setIndicatorString("Worker: Returning cheese to king " + spawnLoc);
            navigate(spawnLoc, 3);
            if (rc.canTransferCheese(spawnLoc, rc.getRawCheese())) {
                if (catReport != 0 ) { if (rc.squeak(catReport)) catReport = 0; }
                else { rc.transferCheese(spawnLoc, rc.getRawCheese()); }
            }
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
            if (rc.isTurningReady()) rc.turn(rc.getDirection().rotateLeft());
            return;
        }
        int mineCount = rc.readSharedArray(8);
        if (mineCount == 0) { rc.setIndicatorString("Worker: No mines known"); return; }
        int mi = currentMineIndex % mineCount;
        MapLocation mine = new MapLocation(rc.readSharedArray(mi * 2), rc.readSharedArray(mi * 2 + 1));
        rc.setIndicatorString("Worker: -> mine" + currentMineIndex + " " + mine);
        if (navigate(mine, 1)) { currentMineIndex = (currentMineIndex + 1) % mineCount; coordVisits.clear(); }
    }

    protected void scoutTurn() throws GameActionException {
        if (idleCount >= WORKER_TIMEOUT) { rc.setIndicatorString("No Reassign->Worker"); type = BabyType.WORKER; return; }
         // TODO KILL ME
        if (rc.isCooperation()) { RobotInfo[] n = rc.senseNearbyRobots(); for (RobotInfo i : n) if (i.getTeam() != rc.getTeam() && i.getType() != UnitType.CAT) { MapLocation loc = i.getLocation(); if (rc.canAttack(loc)) rc.attack(loc); else { rc.setIndicatorString("Debug: ->enemy"); navigate(loc, 1); } return; } }
        RobotInfo[] nearby = rc.senseNearbyRobots();
        for (RobotInfo info : nearby) if (info.getType() == UnitType.CAT) { MapLocation loc = info.getLocation(); catReport = -3601 * rc.getRoundNum() + (60 * loc.x + loc.y); break; }
        if (target == null) {
            rc.setIndicatorString("SCOUT: Waiting for assignment");
            idleCount++;
            if (listenForMessages()) idleCount = 0;
        }
        Set<Integer> known = new HashSet<>();
        int n = rc.readSharedArray(8);
        for (int i = 0; i < n; i++) known.add(rc.readSharedArray(i * 2) * ENCODE + rc.readSharedArray(i * 2 + 1));
        for (MapInfo info : rc.senseNearbyMapInfos()) {
            MapLocation m = info.getMapLocation();
            if (info.hasCheeseMine() && !foundMines.contains(m) && !known.contains(m.x * ENCODE + m.y)) foundMines.add(m);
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

    protected Set<Integer> getRepeatVisits() {
        int cutoff = rc.getRoundNum() - 15;
        java.util.Iterator<VisitRecord> it = coordVisits.iterator();
        while (it.hasNext()) if (it.next().round <= cutoff) it.remove();
        Map<Integer, Integer> counts = new HashMap<>();
        for (VisitRecord v : coordVisits) { int k = v.x * ENCODE + v.y; counts.put(k, counts.getOrDefault(k, 0) + 1); }
        Set<Integer> repeats = new HashSet<>();
        for (Map.Entry<Integer, Integer> e : counts.entrySet()) if (e.getValue() > 1) repeats.add(e.getKey());
        return repeats;
    }

    protected boolean navigate(MapLocation dest, int tolerance) throws GameActionException {
        if (dest == null || !rc.isMovementReady()) return false;
        MapLocation myLoc = rc.getLocation();
        coordVisits.add(new VisitRecord(rc.getRoundNum(), myLoc.x, myLoc.y));
        if (myLoc.distanceSquaredTo(dest) <= tolerance * tolerance) return true;
        Set<Integer> repeatVisits = getRepeatVisits();
        Direction targetDir = myLoc.directionTo(dest);
        MapLocation forward = myLoc.add(targetDir);
        if (rc.canMove(targetDir) && !repeatVisits.contains(forward.x * ENCODE + forward.y)) {
            stuckCount = 0;
            if (rc.getDirection() != targetDir && rc.isTurningReady()) rc.turn(targetDir);
            if (rc.getDirection() == targetDir) rc.move(targetDir);
            return false;
        }
        if (!repeatVisits.contains(forward.x * ENCODE + forward.y) && rc.canRemoveDirt(forward)) {
            stuckCount = 0;
            if (rc.getDirection() != targetDir && rc.isTurningReady()) rc.turn(targetDir);
            if (rc.getDirection() == targetDir) rc.removeDirt(forward);
            return false;
        }
        // Else wall-follow: try current dir then rotate left/right up to 5 times
        Direction current = rc.getDirection();
        for (int i = 0; i < 5; i++) {
            MapLocation next = myLoc.add(current);
            if (rc.canMove(current) && !repeatVisits.contains(next.x * ENCODE + next.y)) {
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

    // Scout: bytes/3601==id, waypoint in bytes%3601. Warrior: bytes==MAX_INT-1 (don't timeout to worker).
    protected boolean listenForMessages() throws GameActionException {
        for (Message msg : rc.readSqueaks(rc.getRoundNum())) {
            if (msg.getBytes() == Integer.MAX_VALUE - 1) { type = BabyType.WARRIOR; warriorSpawnCoop = rc.isCooperation(); return true; }
            if (msg.getBytes() / 3601 == rc.getID()) {
                int p = msg.getBytes() % 3601;
                spawnLoc = new MapLocation(msg.getSource().x, msg.getSource().y);
                target = new MapLocation(p / 60, p % 60);
                returning = false; coordVisits.clear(); assignmentRound = rc.getRoundNum(); foundMines.clear(); reporting = false;
                type = BabyType.SCOUT;
                return true;
            }
        }
        return false;
    }

    protected void warriorTurn() throws GameActionException {
        if (rc.isCooperation() != warriorSpawnCoop) rc.disintegrate();
        if (warriorAttackTarget == null) warriorAttackTarget = new MapLocation(rc.readSharedArray(11), rc.readSharedArray(12));
        MapLocation myLoc = rc.getLocation();
        if (myLoc.distanceSquaredTo(warriorAttackTarget) <= 4) {
            MapLocation catLoc = null;
            for (RobotInfo info : rc.senseNearbyRobots()) if (info.getType() == UnitType.CAT) { catLoc = info.getLocation(); break; }
            if (catLoc != null) {
                warriorTurnsAtDestNoCat = 0;
                if (rc.canAttack(catLoc)) rc.attack(catLoc);
                else { rc.setIndicatorString("Warrior: -> cat" + catLoc); navigate(catLoc, 1); }
                return;
            }
            warriorTurnsAtDestNoCat++;
            if (warriorTurnsAtDestNoCat > 200) {
                if (!warriorSpinning) { warriorSpinning = true; warriorSpinIndex = 0; warriorSawTrapDuringSpin = false; }
                if (warriorSpinning) {
                    if (rc.getDirection() != SPIN_DIRS[warriorSpinIndex] && rc.isTurningReady()) rc.turn(SPIN_DIRS[warriorSpinIndex]);
                    else {
                        for (MapInfo info : rc.senseNearbyMapInfos()) {
                            MapLocation loc = info.getMapLocation();
                            if (rc.canRemoveCatTrap(loc)) { rc.removeCatTrap(loc); warriorSawTrapDuringSpin = true; }
                        }
                        warriorSpinIndex++;
                        if (warriorSpinIndex >= 4) {
                            if (!warriorSawTrapDuringSpin) {rc.disintegrate(); System.out.println("Warrior: Disintegrated"); }
                            warriorSpinning = false; warriorSpinIndex = 0; warriorTurnsAtDestNoCat = 0;
                        }
                    }
                    return;
                }
            }
            rc.squeak(Integer.MAX_VALUE);
            if (rc.isTurningReady()) rc.turn(rc.getDirection().rotateLeft());
            if (warriorPlaceTrap) {
                MapLocation trapLoc = null;
                for (int i = 0; i < 8; i++) {
                    MapLocation adj = myLoc.translate(DX[i], DY[i]);
                    if (rc.canSenseLocation(adj) && rc.senseRobotAtLocation(adj) == null && rc.canPlaceCatTrap(adj)) { trapLoc = adj; break; }
                }
                if (trapLoc != null) { rc.placeCatTrap(trapLoc); warriorPlaceTrap = false; }
                else if (rc.isTurningReady()) rc.turn(rc.getDirection().rotateLeft());
            }
        } else {
            rc.setIndicatorString("Warrior: " + warriorAttackTarget);
            navigate(warriorAttackTarget, 2);
        }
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

    protected void senseCheese() throws GameActionException {
        MapInfo[] infos = rc.senseNearbyMapInfos();
        Set<Integer> passable = new HashSet<>();
        for (int i = 0; i < infos.length; i++) { MapInfo inf = infos[i]; if (inf.isPassable()) { MapLocation l = inf.getMapLocation(); passable.add(l.x * ENCODE + l.y); } }
        MapLocation myLoc = rc.getLocation();
        MapLocation closest = null;
        boolean closestOnDirt = false;
        int best = Integer.MAX_VALUE;
        for (int i = 0; i < infos.length; i++) {
            MapInfo info = infos[i];
            if (info.getCheeseAmount() == 0) continue;
            MapLocation loc = info.getMapLocation();
            int d = myLoc.distanceSquaredTo(loc);
            if (d >= best) continue;
            if (info.isPassable()) { best = d; closest = loc; closestOnDirt = false; continue; }
            int lx = loc.x, ly = loc.y;
            boolean hasNeighbor = false;
            for (int j = 0; j < 8; j++) if (passable.contains((lx + DX[j]) * ENCODE + (ly + DY[j]))) { hasNeighbor = true; break; }
            if (hasNeighbor) { best = d; closest = loc; closestOnDirt = true; }
        }
        target = closest;
        targetOnDirt = closestOnDirt;
    }

    // Squeak cat report (bytes<0) if any, else one mine (x*60+y) or waypoint done (3601+encoded)
    protected void reportHome() throws GameActionException {
        if (catReport != 0) { rc.squeak(catReport); catReport = 0; return; }
        if (!foundMines.isEmpty()) { MapLocation m = foundMines.iterator().next(); foundMines.remove(m); rc.squeak(m.x * 60 + m.y); }
        else { rc.squeak(3601 + (target.x * 60 + target.y)); target = null; returning = false; reporting = false; }
    }

    protected void senseNESW() throws GameActionException {
        if (rc.getTurningCooldownTurns() > 0) return;
        if (!sensingDirections.isEmpty()) {
            Direction d = sensingDirections.remove(0);
            if (rc.getDirection() != d && rc.isTurningReady() && rc.canTurn(d)) rc.turn(d);
        } else { sensingAtWaypoint = false; returning = true; }
    }
}
