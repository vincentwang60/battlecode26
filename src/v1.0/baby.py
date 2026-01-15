from battlecode26 import *
import random
from worker import worker_turn, init_worker
from navigation import navigate

# BABY_RAT controller: dispatches to scout or worker mode
# Scout mode: navigate to waypoint, sense mines, report findings
# Worker mode: cheese collection

# Constants
WORKER_TIMEOUT = 5  # Rounds to wait for assignment before becoming worker
POST_REPORT_TIMEOUT = 10  # Rounds to wait after reporting before becoming worker

# Baby state
spawn_loc = None
waypoint = None
returning = False
wall_follow_direction = None
sensing_at_waypoint = False
sensing_directions = []
coord_visits = {}
assignment_round = 0
found_mines = []
reporting = False
king_id = None
is_worker = False
last_report_round = None
first_turn_round = None

def _listen_for_messages():
    global waypoint, returning, wall_follow_direction, coord_visits, assignment_round, found_mines, reporting, king_id, spawn_loc, is_worker, last_report_round
    for msg in rc.read_squeaks(-1):
        log(f"Baby {rc.get_id()} received message {msg.bytes}")
        if msg.bytes // 3601 == rc.get_id():
            offset = msg.bytes % 3601
            x, y = offset // 60, offset % 60
            waypoint = (x, y)
            returning = False
            wall_follow_direction = random.choice(['left', 'right'])
            coord_visits = {}
            assignment_round = rc.get_round_num()
            found_mines = []
            reporting = False
            king_id = msg.sender_id
            spawn_loc = MapLocation(msg.source_loc['x'], msg.source_loc['y'])
            last_report_round = None
            log(f"Scout {rc.get_id()} assigned waypoint {waypoint}")
            return

def _sense_current_direction():
    """Scan vision cone for mines, check against shared array to avoid duplicates."""
    known = set()
    for i in range(rc.read_shared_array(8)):
        known.add((rc.read_shared_array(i * 2), rc.read_shared_array(i * 2 + 1)))
    for info in rc.sense_nearby_map_infos():
        mine = (info.location.x, info.location.y)
        if info.has_cheese_mine and mine not in found_mines and mine not in known:
            found_mines.append(mine)

def _report_home():
    global found_mines, reporting, waypoint, returning, last_report_round
    if found_mines:
        mine = found_mines.pop(0)
        rc.squeak(mine[0] * 60 + mine[1])
    else:
        rc.squeak(-1)
        waypoint, returning, reporting = None, False, False
        last_report_round = rc.get_round_num()

def _navigate_scout(target):
    """Scout-specific navigation with timeout and reporting triggers."""
    global returning, sensing_at_waypoint, sensing_directions, reporting
    
    # Timeout: give up after 50 turns
    if not returning and rc.get_round_num() - assignment_round >= 50:
        returning = True
        return
    
    # Start reporting when king is within 4 tiles
    if returning and distance_squared_to(target, rc.get_location()) <= 16:
        reporting = True
        return
    
    # Use shared navigation
    reached = navigate(target, coord_visits, wall_follow_direction)
    
    # Handle reaching destination
    if reached:
        if returning:
            reporting = True
        else:
            sensing_at_waypoint, sensing_directions = True, [Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST]

def _sense_nesw():
    """Turn through cardinal directions and sense for mines."""
    global sensing_at_waypoint, sensing_directions, returning
    if rc.get_turning_cooldown_turns() > 0:
        return
    if sensing_directions:
        next_dir = sensing_directions[0]
        if rc.get_direction() != next_dir:
            if rc.is_turning_ready() and rc.can_turn(next_dir):
                rc.turn(next_dir)
            return
        _sense_current_direction()
        sensing_directions.pop(0)
    else:
        sensing_at_waypoint, returning = False, True

def baby_turn():
    """Main entry point for BABY_RAT units."""
    global is_worker, first_turn_round, spawn_loc
    try:
        # Track first turn
        if first_turn_round is None:
            first_turn_round = rc.get_round_num()
        
        if is_worker:
            rc.set_indicator_string("WORKER")
            worker_turn()
            return
        
        # Timeout 1: No assignment after WORKER_TIMEOUT rounds since spawn (only for never-assigned babies)
        if waypoint is None and last_report_round is None and rc.get_round_num() - first_turn_round >= WORKER_TIMEOUT:
            log(f"Baby {rc.get_id()} - no assignment for {WORKER_TIMEOUT} rounds, becoming worker")
            rc.set_indicator_string("Timeout->Worker")
            is_worker = True
            if spawn_loc:
                init_worker(spawn_loc)
            # Use king's location as fallback if we never got spawn_loc
            elif king_id is None:
                init_worker(rc.get_location())  # Fallback to current location
            return
        
        # Timeout 2: No message after POST_REPORT_TIMEOUT turns post-report
        if last_report_round and rc.get_round_num() - last_report_round >= POST_REPORT_TIMEOUT:
            log(f"Baby {rc.get_id()} - no reassignment after report, becoming worker")
            rc.set_indicator_string("NoReassign->Worker")
            is_worker = True
            if spawn_loc:
                init_worker(spawn_loc)
            return
        
        if waypoint is None:
            rc.set_indicator_string("SCOUT: Waiting for assignment")
            _listen_for_messages()
        elif waypoint is not None:
            if reporting:
                rc.set_indicator_string(f"SCOUT: Reporting ({len(found_mines)} mines)")
                _report_home()
            elif sensing_at_waypoint:
                rc.set_indicator_string(f"SCOUT: Sensing @ waypoint {waypoint}")
                _sense_nesw()
            else:
                target = spawn_loc if returning else MapLocation(waypoint[0], waypoint[1])
                status = f"Returning->{target}" if returning else f"->{waypoint}"
                rc.set_indicator_string(f"SCOUT: {status}")
                _navigate_scout(target)
    except GameActionException as e:
        log("GameActionException: " + str(e))
    except Exception as e:
        log("Exception: " + str(e))

