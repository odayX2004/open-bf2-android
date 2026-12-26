# Stand-in for the part of realitymemory that reads the original game client. Only the tutorial imports it by name.
import bf2

import realitymemory


def init():
    pass


def onGameStatusChanged(status):
    pass


def _write(send, name, val):
    for player in bf2.playerManager.getPlayers():
        if not player.isAIPlayer():
            send(player, name, val)


def HUD_setbool(name, val):
    _write(realitymemory.sendHudVarWriteEventBool, name, val)


def HUD_setint(name, val):
    _write(realitymemory.sendHudVarWriteEventInt, name, val)


def HUD_setfloat(name, val):
    _write(realitymemory.sendHudVarWriteEventFloat, name, val)


def HUD_setwstring(name, val):
    _write(realitymemory.sendHudVarWriteEventWstring, name, val)


HUD_setstring = HUD_setwstring_fromwidechar = HUD_setwstring
