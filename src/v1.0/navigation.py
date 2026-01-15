from battlecode26 import *

def navigate(target, coord_visits, wall_follow_direction, tolerance=2):
    """
    Generic navigation to target using wall-follow pathfinding with cycle detection.
    
    Args:
        target: MapLocation to navigate to
        coord_visits: dict tracking visit counts for cycle detection
        wall_follow_direction: 'left' or 'right' for wall-follow rule
        tolerance: distance squared threshold for "reached" (default 2)
    
    Returns:
        bool: True if reached destination (within tolerance), False otherwise
    """
    if rc.get_movement_cooldown_turns() > 0 and rc.get_turning_cooldown_turns() > 0:
        return False
    
    # Check if reached destination
    if distance_squared_to(rc.get_location(), target) <= tolerance ** 2:
        return True
    
    # Face target direction
    target_dir = direction_to(rc.get_location(), target)
    if rc.get_direction() != target_dir:
        if rc.can_turn(target_dir):
            rc.turn(target_dir)
        return False
    
    # Try optimal move
    if rc.can_move(target_dir):
        rc.move(target_dir)
        return False
    
    # Wall-follow with cycle detection
    loc = (rc.get_location().x, rc.get_location().y)
    visit_count = coord_visits.get(loc, 0)
    coord_visits[loc] = visit_count + 1
    available = []
    scan_dir = target_dir
    for _ in range(8):
        scan_dir = scan_dir.rotate_left() if wall_follow_direction == 'left' else scan_dir.rotate_right()
        if rc.can_move(scan_dir):
            available.append(scan_dir)
    if available:
        rc.move(available[visit_count % len(available)])
    
    return False

