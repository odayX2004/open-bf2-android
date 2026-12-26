// See ProjectReality.h.
#include <Python.h>

#include "ProjectReality.h"

// declared ahead of PyArg.h, whose py_arg<> finds it only then (defined in py/Objects.cpp)
namespace dice { namespace hfe {
namespace world { class IObject; }
namespace python { int parse_arg(PyObject* o, world::IObject*& out); }
} }

#include "Core/Ids.h"
#include "Game/HudInformationLayer.h"
#include "Game/IGame.h"
#include "Game/IGameLogic.h"
#include "Game/Main/BF2ClientSeams.h"
#include "Game/Objects/Game/Soldier.h"
#include "Game/Objects/Game/SupplyObject.h"
#include "Game/Objects/IObject.h"
#include "Game/Objects/IObjectTemplate.h"
#include "Game/Objects/IPlayer.h"
#include "Game/Objects/ISoldier.h"
#include "Game/Objects/ISpawnPoint.h"
#include "Game/Objects/IWeaponObject.h"
#include "Game/Objects/ObjectLayoutAccess.h"
#include "Game/Python/PythonHost.h"
#include "Game/Python/py/PyArg.h"
#include "IO/File/File.h"
#include "IO/Input/PlayerInput.h"
#include "Math/Mat4.h"
#include "Math/Vec3.h"
#include "Menu/BF2HudManager.h"
#include "Menu/HudInformationAdapter.h"
#include "Physics/IPhysicsNode.h"
#include "Scene/Object/ObjectTypes/Game/IPlayerControlObject.h"
#include "Scene/Object/PlayerManager.h"

#include <algorithm>
#include <cfloat>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <set>
#include <vector>

namespace dice { namespace hfe {

namespace world { extern PlayerManager* playerManager; }

namespace python {

namespace projectreality {

// The two places where the engine keeps the value private (friends of the class, see Soldier.h, SupplyObject.h).
struct Access
{
    static SprintState& sprint(world::Soldier* s) { return s->m_sprintState; }
    static float& ammo(world::SupplyObject* s) { return s->m_ammoStorage; }
};

namespace {

struct Module { const char* name; const char* source; };
const Module standIns[] = {
#include "ProjectRealityModules.inc"
};

bool tracing()
{
    static const bool on = std::getenv("BF2_PR_TRACE") != 0;
    return on;
}

PyObject* none()
{
    Py_INCREF(Py_None);
    return Py_None;
}

world::IPhysicsNode* physics(world::IObject* object)
{
    world::IPhysicsNode* const node =
        static_cast<world::IPhysicsNode*>(world::object_detail::LayoutAccess::physicsNode(object));
    return node && node->getIsMobile() ? node : 0;
}

world::Soldier* soldier(world::IObject* object)
{
    const world::IObjectTemplate* const t = world::object_detail::LayoutAccess::objectTemplate(object);
    return t && t->getClassID() == world::CID_SoldierTemplate ? static_cast<world::Soldier*>(object) : 0;
}

world::SupplyObject* supplies(world::IObject* object)
{
    const world::IObjectTemplate* const t = world::object_detail::LayoutAccess::objectTemplate(object);
    return t && t->getClassID() == world::CID_SupplyObjectTemplate ? static_cast<world::SupplyObject*>(object) : 0;
}

template <class T>
T* query(world::IObject* object, unsigned int iid)
{
    return static_cast<T*>(object->queryInterface(iid));
}

PyObject* vector(const Vec3& v) { return Py_BuildValue("(fff)", v.x, v.y, v.z); }
PyObject* boolean(bool value) { return PyBool_FromLong(value); }

PyObject* positionAndQuaternion(world::IObject* object)
{
    const float* const m = object->getAbsoluteTransformation().m;
    float x, y, z, w;
    const float trace = m[0] + m[5] + m[10];
    if (trace > 0.0f)
    {
        const float s = std::sqrt(trace + 1.0f) * 2.0f;
        w = 0.25f * s; x = (m[6] - m[9]) / s; y = (m[8] - m[2]) / s; z = (m[1] - m[4]) / s;
    }
    else if (m[0] > m[5] && m[0] > m[10])
    {
        const float s = std::sqrt(1.0f + m[0] - m[5] - m[10]) * 2.0f;
        w = (m[6] - m[9]) / s; x = 0.25f * s; y = (m[4] + m[1]) / s; z = (m[8] + m[2]) / s;
    }
    else if (m[5] > m[10])
    {
        const float s = std::sqrt(1.0f + m[5] - m[0] - m[10]) * 2.0f;
        w = (m[8] - m[2]) / s; x = (m[4] + m[1]) / s; y = 0.25f * s; z = (m[9] + m[6]) / s;
    }
    else
    {
        const float s = std::sqrt(1.0f + m[10] - m[0] - m[5]) * 2.0f;
        w = (m[1] - m[4]) / s; x = (m[8] + m[2]) / s; y = (m[9] + m[6]) / s; z = 0.25f * s;
    }
    return Py_BuildValue("((fff)(ffff))", m[12], m[13], m[14], x, y, z, w);
}

PyObject* pr_init(PyObject*, PyObject*) { return none(); }

// host.pr_get(object, name): the value, or None when the object has no such thing
PyObject* pr_get(PyObject*, PyObject* args)
{
    world::IObject* object = 0;
    std::string name;
    if (py_arg<world::IObject*>(args, 0, object) + py_arg<std::string>(args, 1, name))
        return 0;

    if (name == "id")
        return PyInt_FromLong(object->getObjectId());
    if (name == "rotationMatrix")
    {
        const float* const m = object->getAbsoluteTransformation().m;
        return Py_BuildValue("(fffffffff)", m[0], m[1], m[2], m[4], m[5], m[6], m[8], m[9], m[10]);
    }
    if (name == "positionAndQuaternion")
        return positionAndQuaternion(object);

    world::IPhysicsNode* const node = physics(object);
    if (name == "dynamicPhysics")
        return boolean(node != 0);
    if (node)
    {
        if (name == "velocity")        return vector(node->getPositionalSpeed());
        if (name == "angularVelocity") return vector(node->getRotationalSpeed());
        if (name == "onGround")        return boolean(node->getHasContact());
        if (name == "gravityMod")      return PyFloat_FromDouble(node->getGravityModifier());
        if (name == "sleepiness")      return PyInt_FromLong(node->getSleepiness());
    }
    if (name == "pcoId")
    {
        if (world::IPlayerControlObject* const pco =
                query<world::IPlayerControlObject>(object, world::IID_IPlayerControlObject))
            return PyInt_FromLong(pco->getPcoId());
    }
    if (name == "spawnGroup")
    {
        if (ISpawnPoint* const point = query<ISpawnPoint>(object, IID_ISpawnPoint))
            return PyInt_FromLong(point->getSpawnGroupId());
    }
    if (name == "supplyAmmo")
    {
        if (world::SupplyObject* const crate = supplies(object))
            return PyFloat_FromDouble(Access::ammo(crate));
    }
    if (world::Soldier* const s = soldier(object))
    {
        SprintState& sprint = Access::sprint(s);
        if (name == "stamina")            return PyFloat_FromDouble(sprint.m_stamina);
        if (name == "staminaDissipation") return PyFloat_FromDouble(sprint.m_constant0);
        if (name == "staminaRecovery")    return PyFloat_FromDouble(sprint.m_constant1);
        if (name == "pose")               return PyInt_FromLong(s->getPose());
    }
    if (world::IWeaponObject* const weapon = query<world::IWeaponObject>(object, world::IID_IWeaponObject))
    {
        const int magazines = weapon->getCurrentNrOfMags();     // 0 without an ammo component; else loaded + spare
        if (name == "magazines" && magazines > 0)        return PyInt_FromLong(magazines);
        if (name == "reserveMagazines" && magazines > 0) return PyInt_FromLong(magazines - 1);
        if (name == "magazineAmmo" && magazines > 0)     return PyInt_FromLong(weapon->getAmmoInMag(0));
        if (name == "heat")                              return PyFloat_FromDouble(weapon->getHeat());
        if (name == "zoomLevel")                         return PyInt_FromLong(weapon->getZoom());
    }
    return none();
}

// host.pr_set(object, name, value): True when the object has it
PyObject* pr_set(PyObject*, PyObject* args)
{
    world::IObject* object = 0;
    std::string name;
    if (py_arg<world::IObject*>(args, 0, object) + py_arg<std::string>(args, 1, name))
        return 0;
    PyObject* const value = PyTuple_GetItem(args, 2);
    if (!value)
        return 0;

    if (name == "velocity" || name == "angularVelocity")
    {
        Vec3 v;
        if (!PyArg_ParseTuple(value, "fff", &v.x, &v.y, &v.z))
            return 0;
        world::IPhysicsNode* const node = physics(object);
        if (!node)
            return boolean(false);
        node->setIsAwake();
        if (name == "velocity")
            node->setPositionalSpeed(v);
        else
            node->setRotationalSpeed(v);
        return boolean(true);
    }

    const double number = PyFloat_AsDouble(value);
    if (PyErr_Occurred())
        return 0;
    const float real = static_cast<float>(number);
    const int whole = static_cast<int>(number);

    if (world::IPhysicsNode* const node = physics(object))
    {
        if (name == "gravityMod")    { node->setGravityModifier(real); return boolean(true); }
        if (name == "sleepiness")    { node->setSleepiness(whole); return boolean(true); }
        if (name == "sleepinessMax") { node->setSleepTimeout(whole); return boolean(true); }
    }
    if (name == "supplyAmmo")
    {
        if (world::SupplyObject* const crate = supplies(object))
        {
            Access::ammo(crate) = real;
            return boolean(true);
        }
    }
    if (world::Soldier* const s = soldier(object))
    {
        SprintState& sprint = Access::sprint(s);
        if (name == "stamina")            { s->setSprintStamina(real); return boolean(true); }
        if (name == "staminaDissipation") { sprint.m_constant0 = real; return boolean(true); }
        if (name == "staminaRecovery")    { sprint.m_constant1 = real; return boolean(true); }
    }
    if (world::IWeaponObject* const weapon = query<world::IWeaponObject>(object, world::IID_IWeaponObject))
    {
        const int magazines = weapon->getCurrentNrOfMags();
        if (name == "heat")                              { weapon->setHeat(real); return boolean(true); }
        if (name == "reserveMagazines" && magazines > 0) { weapon->setCurrentNrOfMags(whole + 1); return boolean(true); }
        if (name == "magazineAmmo" && magazines > 0)     { weapon->setAmmoInMag(0, whole); return boolean(true); }
        if (name == "rearm")
        {
            weapon->reloadAmmoPercent(1.0f, false);
            return boolean(true);
        }
    }
    return boolean(false);
}

world::IPlayer* playerArg(PyObject* args)
{
    int index = 0;
    if (py_arg<int>(args, 0, index))
        return 0;
    world::IPlayer* const player = world::playerManager->getPlayerFromId(index);
    if (!player)
        PyErr_SetString(PyExc_RuntimeError, "no such player");
    return player;
}

// host.pr_input(playerIndex, name): the state of one control of the player
PyObject* pr_input(PyObject*, PyObject* args)
{
    world::IPlayer* const player = playerArg(args);
    std::string name;
    if (!player || py_arg<std::string>(args, 1, name))
        return 0;
    const io::PlayerInput input = player->getPlayerInput();
    const io::PlayerInputMap id = name == "crouch" ? io::PICrouch : name == "sprint" ? io::PISprint
                                : name == "enter" ? io::PIUse : name == "fire" ? io::PIFire
                                : name == "jump" ? io::PIAction : name == "forward" ? io::PIThrottle
                                : name == "side" ? io::PIYaw : io::PINone;
    return PyFloat_FromDouble(id == io::PINone ? 0.0f : input.inputs[id]);
}

PyObject* pr_reset_time_outside(PyObject*, PyObject*) { return none(); }

// host.pr_pick_up_kit(playerIndex, kit)
PyObject* pr_pick_up_kit(PyObject*, PyObject* args)
{
    world::IPlayer* const player = playerArg(args);
    world::IObject* kit = 0;
    if (!player || py_arg<world::IObject*>(args, 1, kit))
        return 0;
    world::IObject* const body = player->getDefaultVehicle();
    if (!body || !soldier(body) || !kit->getNetworkable())
        return boolean(false);
    gameLogic->handlePickup(kit, player, body, false);
    return boolean(true);
}

// host.pr_leave_vehicle(playerIndex): what the player's own exit key does
PyObject* pr_leave_vehicle(PyObject*, PyObject* args)
{
    world::IPlayer* const player = playerArg(args);
    if (!player)
        return 0;
    if (!game || !player->getVehicle() || player->getVehicle() == player->getDefaultVehicle())
        return boolean(false);
    return boolean(game->exitVehicle(player, true, true));
}

// host.pr_hud(playerIndex, event, (name, value...)): a HUD variable of the local player's client
PyObject* pr_hud(PyObject*, PyObject* args)
{
    world::IPlayer* const player = playerArg(args);
    int event = 0;
    PyObject* values = 0;
    if (!player || py_arg<int>(args, 1, event) + py_arg<PyObject*>(args, 2, values))
        return 0;
    if (player != world::playerManager->getLocalHumanPlayer() || !hudManager || !hudManager->getInformationAdapter())
        return none();
    const char *name = 0, *text = "";
    if (!PyArg_ParseTuple(values, "s|s", &name, &text))
        return 0;
    if (std::getenv("BF2_PR_TRACE"))
    {
        // each variable's changes, to see what the scripts tell the player
        static std::map<std::string, std::string> last;
        static int lines = 0;
        std::string& kept = last[name];
        if (kept != text && lines < 400)
        {
            ++lines;
            std::fprintf(stderr, "[pr-hud] event %d: %s = %.120s\n", event, name, text);
        }
        kept = text;
    }
    hud::HudInformationAdapter* const hud = hudManager->getInformationAdapter();
    switch (event)
    {
    case 16:                                        // a text
    {
        std::wstring wide;
        for (const char* c = text; *c; ++c)
            wide += static_cast<wchar_t>(static_cast<unsigned char>(*c));
        hud->setWideString(name, wide);
        break;
    }
    case 18: hud->setInt(name, std::atoi(text)); break;
    case 19: hud->setFloat(name, static_cast<float>(std::atof(text))); break;
    case 20: hud->setBool(name, std::atoi(text) != 0); break;
    default: break;
    }
    return none();
}

PyMethodDef methods[] = {
    { "pr_init", pr_init, METH_VARARGS, 0 },
    { "pr_get", pr_get, METH_VARARGS, 0 },
    { "pr_set", pr_set, METH_VARARGS, 0 },
    { "pr_input", pr_input, METH_VARARGS, 0 },
    { "pr_reset_time_outside", pr_reset_time_outside, METH_VARARGS, 0 },
    { "pr_pick_up_kit", pr_pick_up_kit, METH_VARARGS, 0 },
    { "pr_leave_vehicle", pr_leave_vehicle, METH_VARARGS, 0 },
    { "pr_hud", pr_hud, METH_VARARGS, 0 },
    { 0, 0, 0, 0 }
};

// ---- _realitycore ------------------------------------------------------------------------------------------
// The mod's own Python has this module built in: distances between (x, y, z) positions, and the combat areas, which
// are polygons of (x, z) corners. Written from how the scripts use it.

bool numbers(PyObject* sequence, double* out, int count)
{
    PyObject* const items = PySequence_Fast(sequence, "a position is expected");
    if (!items)
        return false;
    bool good = PySequence_Fast_GET_SIZE(items) >= count;
    if (!good)
        PyErr_SetString(PyExc_ValueError, "the position has too few numbers");
    for (int i = 0; good && i < count; ++i)
    {
        out[i] = PyFloat_AsDouble(PySequence_Fast_GET_ITEM(items, i));
        good = !(out[i] == -1.0 && PyErr_Occurred());
    }
    Py_DECREF(items);
    return good;
}

// the squared distance of the two positions in args, or -1 with an exception set
double squaredDistance(PyObject* args, bool horizontal, double* limit)
{
    PyObject *first = 0, *second = 0;
    double a[3], b[3];
    if (!(limit ? PyArg_ParseTuple(args, "OOd", &first, &second, limit) : PyArg_ParseTuple(args, "OO", &first, &second))
        || !numbers(first, a, 3) || !numbers(second, b, 3))
        return -1.0;
    const double x = a[0] - b[0], y = horizontal ? 0.0 : a[1] - b[1], z = a[2] - b[2];
    return x * x + y * y + z * z;
}

template <bool Horizontal, bool Root> PyObject* calcDistance(PyObject*, PyObject* args)
{
    const double squared = squaredDistance(args, Horizontal, 0);
    return squared < 0.0 ? 0 : PyFloat_FromDouble(Root ? std::sqrt(squared) : squared);
}

template <bool Horizontal> PyObject* isClose(PyObject*, PyObject* args)
{
    double limit = 0.0;
    const double squared = squaredDistance(args, Horizontal, &limit);
    return squared < 0.0 ? 0 : PyBool_FromLong(limit >= 0.0 && squared <= limit * limit);
}

// the position <distance> metres ahead of a position, in the direction of the rotation (yaw, pitch, roll in degrees)
PyObject* calcPosFromPosRot(PyObject*, PyObject* args)
{
    PyObject *position = 0, *rotation = 0;
    double distance = 0.0, p[3], yaw[1];
    if (!PyArg_ParseTuple(args, "OOd", &position, &rotation, &distance) || !numbers(position, p, 3)
        || !numbers(rotation, yaw, 1))
        return 0;
    const double angle = yaw[0] * 3.14159265358979323846 / 180.0;
    return Py_BuildValue("(ddd)", p[0] + std::sin(angle) * distance, p[1], p[2] + std::cos(angle) * distance);
}

// (point, corners) -> the point as x, z and the corners
bool polygonArguments(PyObject* args, double* point, std::vector<double>& corners)
{
    PyObject *position = 0, *points = 0;
    if (!PyArg_ParseTuple(args, "OO", &position, &points))
        return false;
    double p[3];
    if (PySequence_Size(position) == 2) // already x, z
    {
        if (!numbers(position, point, 2))
            return false;
    }
    else
    {
        if (!numbers(position, p, 3))
            return false;
        point[0] = p[0];
        point[1] = p[2];
    }
    PyObject* const items = PySequence_Fast(points, "a list of points is expected");
    if (!items)
        return false;
    bool good = true;
    for (Py_ssize_t i = 0; good && i < PySequence_Fast_GET_SIZE(items); ++i)
    {
        double corner[2];
        good = numbers(PySequence_Fast_GET_ITEM(items, i), corner, 2);
        corners.push_back(corner[0]);
        corners.push_back(corner[1]);
    }
    Py_DECREF(items);
    return good;
}

PyObject* isPointInPolygon(PyObject*, PyObject* args)
{
    double p[2];
    std::vector<double> c;
    if (!polygonArguments(args, p, c))
        return 0;
    bool inside = false;
    const size_t count = c.size() / 2;
    for (size_t i = 0, j = count - 1; i < count; j = i++)
    {
        const double xi = c[i * 2], zi = c[i * 2 + 1], xj = c[j * 2], zj = c[j * 2 + 1];
        if ((zi > p[1]) != (zj > p[1]) && p[0] < (xj - xi) * (p[1] - zi) / (zj - zi) + xi)
            inside = !inside;
    }
    return PyBool_FromLong(inside);
}

PyObject* calcDistanceToPolygon(PyObject*, PyObject* args)
{
    double p[2];
    std::vector<double> c;
    if (!polygonArguments(args, p, c))
        return 0;
    double best = DBL_MAX;
    const size_t count = c.size() / 2;
    for (size_t i = 0, j = count - 1; i < count; j = i++)
    {
        const double x = c[i * 2] - c[j * 2], z = c[i * 2 + 1] - c[j * 2 + 1];
        const double length = x * x + z * z;
        double t = length > 0.0 ? ((p[0] - c[j * 2]) * x + (p[1] - c[j * 2 + 1]) * z) / length : 0.0;
        t = t < 0.0 ? 0.0 : t > 1.0 ? 1.0 : t;
        const double dx = p[0] - c[j * 2] - t * x, dz = p[1] - c[j * 2 + 1] - t * z;
        best = std::min(best, dx * dx + dz * dz);
    }
    return PyFloat_FromDouble(best == DBL_MAX ? best : std::sqrt(best));
}

PyMethodDef coreMethods[] = {
    { "calcDistance", calcDistance<false, true>, METH_VARARGS, 0 },
    { "calcDistanceSquared", calcDistance<false, false>, METH_VARARGS, 0 },
    { "calcHorizDistance", calcDistance<true, true>, METH_VARARGS, 0 },
    { "calcHorizDistanceSquared", calcDistance<true, false>, METH_VARARGS, 0 },
    { "isClose", isClose<false>, METH_VARARGS, 0 },
    { "isCloseHoriz", isClose<true>, METH_VARARGS, 0 },
    { "calcPosFromPosRot", calcPosFromPosRot, METH_VARARGS, 0 },
    { "isPointInPolygon", isPointInPolygon, METH_VARARGS, 0 },
    { "calcDistanceToPolygon", calcDistanceToPolygon, METH_VARARGS, 0 },
    { 0, 0, 0, 0 }
};

} // namespace

void initializePython(PyObject* hostModule)
{
    if (!hostModule)
        return;
    for (PyMethodDef* m = methods; m->ml_name; ++m)
        PyModule_AddObject(hostModule, m->ml_name, PyCFunction_New(m, 0));
    Py_InitModule("_realitycore", coreMethods);

    PyObject* const sources = PyDict_New();
    const char* boot = 0;
    for (const Module& module : standIns)
    {
        if (std::string(module.name) == "openbf2_boot")
        {
            boot = module.source;
            continue;
        }
        PyObject* const text = PyString_FromString(module.source);
        PyDict_SetItemString(sources, module.name, text);
        Py_DECREF(text);
    }
    PyObject* const globals = PyDict_New();
    PyDict_SetItemString(globals, "__builtins__", PyEval_GetBuiltins());
    PyDict_SetItemString(globals, "openbf2_modules", sources);
    PyObject* const result = PyRun_String(boot, Py_file_input, globals, globals);
    if (result)
        Py_DECREF(result);
    else
        PyErr_Print();
    // globals stays alive: the functions of the boot script refer to it
    Py_DECREF(sources);
}

void reportPythonError(const char* where)
{
    if (!PyErr_Occurred())
        return;
    PyObject *type = 0, *value = 0, *trace = 0;
    PyErr_Fetch(&type, &value, &trace);
    Py_XINCREF(type);
    Py_XINCREF(value);
    Py_XINCREF(trace);
    PyErr_Restore(type, value, trace);
    const std::string text = pythonHost()->getExceptionText(); // prints and clears
    PyErr_Restore(type, value, trace);
    static std::set<std::string> seen;
    if (seen.size() < 200 && seen.insert(text).second)
        std::fprintf(stderr, "[pr] script error in %s:\n%s\n", where, text.c_str());
}

void scriptOutput(const std::string& text)
{
    if (tracing() && !text.empty())
        std::fprintf(stderr, "[pr-script] %s\n", text.c_str());
}

namespace {
// The layer's kind ("coopinfantry") for this mode and size, from Levels/<level>/info/<level>.desc.
std::string layerType(const std::string& level, const std::string& gameMode, int size)
{
    io::File file;
    if (!file.open("Levels/" + level + "/info/" + level + ".desc", io::IFileSystem::FILEMODE_READ,
                   static_cast<io::IFileSystem::FileAccess>(0), 2))
        return std::string();
    std::string text(static_cast<std::size_t>(file.getSize() > 0 ? file.getSize() : 0), '\0');
    if (text.empty() || file.read(&text[0], static_cast<unsigned int>(text.size())) != text.size())
        return std::string();
    const std::string::size_type mode = text.find("<mode type=\"" + gameMode + "\"");
    if (mode == std::string::npos)
        return std::string();
    const std::string::size_type end = text.find("</mode>", mode);
    const std::string players = "players=\"" + std::to_string(size) + "\"";
    for (std::string::size_type at = text.find("<maptype", mode); at < end; at = text.find("<maptype", at + 1))
    {
        const std::string tag = text.substr(at, text.find('>', at) - at);
        const std::string::size_type type = tag.find(" type=\"");
        if (tag.find(players) != std::string::npos && type != std::string::npos)
            return tag.substr(type + 7, tag.find('"', type + 7) - type - 7);
    }
    return std::string();
}
}

bool localNetwork(const std::string& address)
{
    unsigned a = 0, b = 0, c = 0, d = 0;
    char more = 0;
    if (std::sscanf(address.c_str(), "%3u.%3u.%3u.%3u%c", &a, &b, &c, &d, &more) != 4 || a > 255 || b > 255 || c > 255 || d > 255)
        return false;
    return a == 10 || a == 127 || (a == 172 && b >= 16 && b <= 31) || (a == 192 && b == 168) || (a == 169 && b == 254);
}

void startLevel(const std::string& level, const std::string& gameMode, int size, bool hosted)
{
    if (!g_hudInformationLayer || !hudManager)
        return;
    HudInformationLayer* const hud = static_cast<HudInformationLayer*>(g_hudInformationLayer);
    if (bool* missing = hud->getBoolByName("PrLauncherMissing"))
        *missing = !hosted;
    const auto text = [](const std::string& key, const std::string& fallback)
    {
        const std::wstring found = hudManager->getLocalizedString(key);
        return found.empty() || found == std::wstring(key.begin(), key.end())
            ? std::wstring(fallback.begin(), fallback.end()) : found;
    };
    const std::string type = layerType(level, gameMode, size);
    std::wstring title = text("HUD_LEVELNAME_" + level, level);
    if (!type.empty())
        title += L" - " + text("GAMEMODE_" + type, type);
    if (const wchar_t** shown = hud->getWideStringByName("PrLayerTitle"))
    {
        static std::wstring kept;                        // the HUD keeps the pointer
        kept.swap(title);
        *shown = kept.c_str();
    }
}

} } } } // namespace dice::hfe::python::projectreality
