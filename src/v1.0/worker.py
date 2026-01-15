from battlecode26 import *
import random
from navigation import navigate

# Worker state
king_location = None
current_mine_index = 0
carrying_cheese = False
target_location = None
coord_visits = {}
wall_follow_direction = None

def init_worker(spawn_loc):
    """Initialize worker with king location from scout phase."""
    global king_location, wall_follow_direction
    king_location = spawn_loc
    wall_follow_direction = random.choice(['left', 'right'])

def _get_mines_from_shared_array():
    """Read mine locations from shared array."""
    mine_count = rc.read_shared_array(8)
    mines = []
    for i in range(mine_count):
        x = rc.read_shared_array(i * 2)
        y = rc.read_shared_array(i * 2 + 1)
        mines.append((x, y))
    return mines

def _sense_cheese():
    """Sense for cheese in vision range. Returns closest cheese location or None."""
    closest_cheese = None
    closest_dist = float('inf')
    my_loc = rc.get_location()
    
    for info in rc.sense_nearby_map_infos():
        if info.cheese_amount > 0 and info.is_passable:
            dist = distance_squared_to(my_loc, info.location)
            if dist < closest_dist:
                closest_dist = dist
                closest_cheese = info.location
    return closest_cheese

def worker_turn():
    """Worker behavior: collect cheese from mines, return to king."""
    global current_mine_index, carrying_cheese, target_location, coord_visits
    
    try:
        if king_location is None:
            rc.set_indicator_string("Worker: No king location")
            log("Worker has no king_location, idling")
            return
        
        # If carrying cheese, return to king
        if carrying_cheese:
            rc.set_indicator_string(f"Worker: Returning cheese ({rc.get_raw_cheese()})")
            navigate(king_location, coord_visits, wall_follow_direction, 3)
            if rc.can_transfer_cheese(king_location, rc.get_raw_cheese()):
                rc.transfer_cheese(king_location, rc.get_raw_cheese())
                carrying_cheese = False
                coord_visits = {}
            return
        
        # If navigating to cheese, check if we can pick it up or if it's gone
        if target_location:
            rc.set_indicator_string(f"Worker: ->cheese @{target_location}")
            # Check if we're on top of the cheese
            if rc.get_location().x == target_location.x and rc.get_location().y == target_location.y:
                if rc.can_pick_up_cheese(target_location):
                    rc.pick_up_cheese(target_location)
                    carrying_cheese = True
                    target_location = None
                    coord_visits = {}
                    return
                else:
                    # Cheese was picked up by someone else
                    target_location = None
                    coord_visits = {}
                    return
            # Check if cheese disappeared (someone else got it)
            if rc.can_sense_location(target_location):
                cheese_still_there = False
                for info in rc.sense_nearby_map_infos():
                    if info.location.x == target_location.x and info.location.y == target_location.y:
                        if info.cheese_amount > 0:
                            cheese_still_there = True
                        break
                if not cheese_still_there:
                    target_location = None
                    coord_visits = {}
                    return
        
        # Sense for cheese
        cheese_loc = _sense_cheese()
        if cheese_loc:
            rc.set_indicator_string(f"Worker: Found cheese @{cheese_loc}")
            target_location = cheese_loc
            navigate(target_location, coord_visits, wall_follow_direction, tolerance=0)
            return
        
        # No cheese visible, navigate to current mine
        mines = _get_mines_from_shared_array()
        if not mines:
            rc.set_indicator_string("Worker: No mines known")
            log("Worker: no mines in shared array")
            return
        
        # Get current mine and navigate to it
        mine = mines[current_mine_index % len(mines)]
        mine_location = MapLocation(mine[0], mine[1])
        rc.set_indicator_string(f"Worker: ->mine{current_mine_index} {mine}")
        reached = navigate(mine_location, coord_visits, wall_follow_direction)
        
        # If reached mine and still no cheese, move to next mine
        if reached:
            cheese_at_mine = _sense_cheese()
            if not cheese_at_mine:
                current_mine_index = (current_mine_index + 1) % len(mines)
                coord_visits = {}
                log(f"Worker {rc.get_id()} - no cheese at mine {mine}, moving to next")
    
    except GameActionException as e:
        log("GameActionException: " + str(e))
    except Exception as e:
        log("Exception: " + str(e))
