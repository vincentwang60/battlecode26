package javabot;

import battlecode.common.*;

public class RobotPlayer {
    static RobotPlayer.Unit unit = null;

    interface Unit {
        void turn() throws GameActionException;
    }

    public static void run(RobotController rc) throws GameActionException {
        while (true) {
            try {
                if (unit == null) unit = rc.getType() == UnitType.RAT_KING ? new King(rc) : new Baby(rc);
                unit.turn();
            } catch (GameActionException e) { System.out.println("GameActionException"); e.printStackTrace(); }
            catch (Exception e) { System.out.println("Exception"); e.printStackTrace(); }
            finally { Clock.yield(); }
        }
    }
}
