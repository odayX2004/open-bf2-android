# Stand-in for Project Reality's realitymemory module in the OpenBF2 client.
#
# The mod's own module reads and patches the memory of the original executables, which this engine is not. This one
# offers the functions the other scripts call and answers them through the engine (host.pr_*, PythonHost.cpp). The
# scripts are told they run on a listen server in the game client (isWindowsListenServer), the mode the mod itself
# uses for local games: it leaves out everything that needs a patched dedicated server.
import struct

import bf2
import host

# Matches are hosted by the player for the player: no remote administration port (a second game on the same machine, or
# one that has just ended, would hold it, and the scripts then stop before anyone can spawn) and no web requests.
import realityconfig_admin
import urllib2

realityconfig_admin.rcon_enabled = False


def _offline(*args, **kwargs):
    raise urllib2.URLError('not used in a local match')


urllib2.urlopen = _offline

isWindowsListenServer = True
isDebuggerListenServer = False

PI_ACTION = 9
PI_USE = 10
PI_WEAPONSELECT1 = 14
PI_POSSELECT1 = 23


class RealityMemoryException(Exception):
    pass


class WeakPtrException(RealityMemoryException):
    pass


class ProjectileSeekTargetException(RealityMemoryException):
    pass


def init():
    host.pr_init()


def onGameStatusChanged(status):
    pass


def onPlayerConnect(player):
    pass


def onPlayerDisconnect(player):
    pass


class CEngine(object):
    """What the scripts' check for impossible steering input reads: this engine clamps the input itself."""
    inputx = inputy = inputz = 0.0


def _getCObjectCasted(obj, cls):
    return cls()


# ---- objects ----------------------------------------------------------------------------------------------

def _get(obj, name):
    return host.pr_get(obj, name)


def _set(obj, name, value):
    if not host.pr_set(obj, name, value):
        raise RealityMemoryException('%s has no %s' % (getattr(obj, 'templateName', obj), name))


def _need(obj, name):
    value = host.pr_get(obj, name)
    if value is None:
        raise RealityMemoryException('%s has no %s' % (getattr(obj, 'templateName', obj), name))
    return value


def getObjectId(obj):
    return _need(obj, 'id')


def getObjectHasDynamicPhysics(obj):
    return bool(_get(obj, 'dynamicPhysics'))


def getVelocity(obj):
    return _need(obj, 'velocity')


def setVelocity(obj, speed):
    _set(obj, 'velocity', tuple(speed))


def getAngularVelocity(obj):
    return _need(obj, 'angularVelocity')


def setAngularVelocity(obj, vec):
    _set(obj, 'angularVelocity', tuple(vec))


def getOnGround(obj):
    return bool(_need(obj, 'onGround'))


def getGravityMod(obj):
    return _need(obj, 'gravityMod')


def setGravityMod(obj, gravitymod):
    _set(obj, 'gravityMod', float(gravitymod))


def setObjectSleepiness(obj, sleepiness):
    host.pr_set(obj, 'sleepiness', int(sleepiness))


def setObjectSleepinessMax(obj, sleepinessMax):
    host.pr_set(obj, 'sleepinessMax', int(sleepinessMax))


def getAbsoluteRotationMatrix(obj):
    return _need(obj, 'rotationMatrix')


def getLagCompensatedPosAndQuat(object, ticksAgo):
    # a local game has no latency to compensate for
    return _need(object, 'positionAndQuaternion')


def getVehiclePCOID(vehicle):
    return _need(vehicle, 'pcoId')


def getSpawnPointSpawnGroup(spawnpoint):
    return _need(spawnpoint, 'spawnGroup')


def getSupplyCrateAmmo(supplyCrate):
    return _need(supplyCrate, 'supplyAmmo')


def setSupplyCrateAmmo(supplyCrate, ammo):
    _set(supplyCrate, 'supplyAmmo', max(0, ammo))


def setTtl(projectile, time):
    host.pr_set(projectile, 'timeToLive', float(time))


# ---- players ----------------------------------------------------------------------------------------------

def sendPlayerButtonClickEvent(player, inputid, time=0.0, value=1.0):
    if not 0 <= inputid <= 0x3F:
        raise Exception('inputid must be between 0 and 0x3F')
    if not 0 <= time <= 25:
        raise Exception('Time must be between 0 and 25')
    if isinstance(value, bool):
        packed = 32512 if value else 0
    else:
        if not -1.0 <= value <= 1.0:
            raise Exception('value must be between -1.0f and 1.0f')
        packed = int(abs(value) * 127) << 8
        if value < 0:
            packed |= 32768
    bf2.gameLogic.sendGameEvent(player, 10, inputid << 24 | int(time * 10) << 16 | packed)


def _button(player, name):
    return host.pr_input(player.index, name)


def getPlayerCrouchButton(player):
    return bool(_button(player, 'crouch'))


def getPlayerSprintButton(player):
    return bool(_button(player, 'sprint'))


def getPlayerJumpButton(player):
    return bool(_button(player, 'jump'))


def getPlayerEnterButton(player):
    return bool(_button(player, 'enter'))


def getPlayerFireButton(player):
    return bool(_button(player, 'fire'))


def getPlayerForwardButton(player):
    return _button(player, 'forward')


def getPlayerSideButton(player):
    return _button(player, 'side')


def getPlayerTotalViewLatency(player):
    return 0.0


def getTimeOutsideWorld(player):
    return 0.0


def resetTimeOutsideWorld(player):
    host.pr_reset_time_outside(player.index)


def setKitTimeStampNow(player, extratime=0):
    pass


def getSLOrder(team, squad):
    return None


def getSLOrderWithType(team, squad):
    return None


# ---- soldiers ---------------------------------------------------------------------------------------------

def getSoldierStamina(soldier):
    return _need(soldier, 'stamina')


def setSoldierStamina(soldier, val):
    _set(soldier, 'stamina', min(1.0, max(0.0, float(val))))


def getSoldierStaminaRecovery(soldier):
    return _need(soldier, 'staminaRecovery')


def setSoldierStaminaRecovery(soldier, val):
    _set(soldier, 'staminaRecovery', float(val))


def getSoldierStaminaDissipation(soldier):
    return _need(soldier, 'staminaDissipation')


def setSoldierStaminaDissipation(soldier, val):
    _set(soldier, 'staminaDissipation', float(val))


def getSoliderPose(soldier):
    return _need(soldier, 'pose')


def getNearestRagdollParticle(position, team=None, maxDistance=6.0):
    return None


def getRagdollParticlePosition(playerParticleTuple):
    return None


def pushRagdollParticle(playerParticleTuple, deltaV, maxSpeed=None):
    return False


def pickUpKit(player, kit):
    if not host.pr_pick_up_kit(player.index, kit):
        raise Exception('Kit could not be picked up')


# ---- weapons ----------------------------------------------------------------------------------------------

def getWeaponHasAmmoComponent(weapon):
    return _get(weapon, 'magazines') is not None


def setWeaponsReserveMagCount(weapon, ammo):
    _set(weapon, 'reserveMagazines', int(ammo))


def getWeaponsReserveMagCount(weapon):
    return _need(weapon, 'reserveMagazines')


def setWeaponsCurrentMagAmmo(weapon, ammo):
    _set(weapon, 'magazineAmmo', int(ammo))


def getWeaponsCurrentMagAmmo(weapon):
    return _need(weapon, 'magazineAmmo')


def getWeaponHeat(weapon, heat=None):
    return _need(weapon, 'heat')


def setWeaponHeat(weapon, heat):
    _set(weapon, 'heat', float(heat))


def getWeaponCurrentZoomLevel(weapon):
    level = _get(weapon, 'zoomLevel')
    return -1 if level is None else level


def getWeaponsDeviationComponent(weapon):
    raise RealityMemoryException('no deviation component access')


def getWeaponsUniqueTarget(weapon):
    raise RealityMemoryException('no target object access')


def getProjectilesSeekTarget(projectile):
    raise ProjectileSeekTargetException('no seek target access')


def rearmPlayer(p):
    vehicle = p.getVehicle()
    if vehicle and vehicle != p.getDefaultVehicle():
        rearmVehicle(vehicle)
    kit = p.getKit()
    if kit:
        rearmKit(kit)


def rearmKit(kit):
    rearmVehicle(kit)


def rearmVehicle(vehicle):
    for child in vehicle.getChildren():
        host.pr_set(child, 'rearm', 1)
        rearmVehicle(child)


def clickPlayerEnterButton(player):
    host.pr_leave_vehicle(player.index)


def _getObjectPtr(obj):                    # printed by a debug command
    return _get(obj, 'id') or 0


# ---- messages to the client's HUD (rhooks in the original client) ------------------------------------------

def _sendRhooksStringEvent(player, eventype, args):
    host.pr_hud(player.index, eventype, tuple([str(a) for a in args]))


def sendRhooksAdminWarnEvent(player, messageContent, display=True, history=True, longDisplay=False):
    if len(messageContent) > 235:
        raise Exception('String too long!')
    if display:
        HudVarWriteEventWstringWithTimedShowvar(player, 'PythonAdminWarning', messageContent, 10 if longDisplay else 5)


def onHideCurrentAdminWarningDisplay(player, cmd=None, args=None):
    if player.isValid():
        HudVarWriteEventWstringWithTimedShowvar(player, 'PythonAdminWarning', '', 0)


def sendHudVarWriteEventWstring(player, varname, value):
    _sendRhooksStringEvent(player, 16, (varname, value))


def sendHudVarWriteEventInt(player, varname, value):
    _sendRhooksStringEvent(player, 18, (varname, value))


def sendHudVarWriteEventFloat(player, varname, value):
    _sendRhooksStringEvent(player, 19, (varname, value))


def sendHudVarWriteEventBool(player, varname, value):
    _sendRhooksStringEvent(player, 20, (varname, '1' if value else '0'))


def sendHudVarWriteEventWstringWithShowvar(player, varname, value):
    sendHudVarWriteEventWstring(player, varname, value)
    sendHudVarWriteEventBool(player, varname + 'Showvar', value != '')


_hideTimers = {}


def _hide(data):
    index, varname = data
    _hideTimers.pop(data, None)
    host.pr_hud(index, 20, (varname + 'Showvar', '0'))


def HudVarWriteEventWstringWithTimedShowvar(player, varname, value, time):
    sendHudVarWriteEventWstringWithShowvar(player, varname, value)
    key = (player.index, varname)
    timer = _hideTimers.pop(key, None)
    if timer:
        timer.destroy()
    if value != '':
        from game import realitytimer      # not at the top: that module's imports lead back here
        _hideTimers[key] = realitytimer.Timer(_hide, max(1, time), 1, key)


# ---- settings of a patched dedicated server: nothing to do in a local game ---------------------------------

def _nothing(*args, **kwargs):
    pass


setPBKickstring = initializePBKickOverride = setAllowJoinSquadWhenDead = _nothing
disablePlayerCloseToMineChecks = setGhostManagerRefreshInTicks = setDisallowFollowPlayer = _nothing
setDisable_DamageSeverelyDamagedVehicles = setServerOfflineMode = setNetworkConfigurations = _nothing
setRecoilGraphSize = setReservedSlotsCount = setNetServerConnectionTimeout = updateFlags = _nothing
fixSquadBug = dumpTemplates = dumpObject = dumpPtr = _nothing


def getReservedSlotsCount():
    return 0
