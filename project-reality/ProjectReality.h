// The Project Reality variant of the client (BF2_PROJECT_REALITY): what the mod's own executable and its native
// helper modules give the mod's scripts, done with this engine. Included by the engine's PythonHost.cpp.
#ifndef OPENBF2_PROJECT_REALITY_H
#define OPENBF2_PROJECT_REALITY_H
#include <string>

struct _object;

namespace dice { namespace hfe { namespace python { namespace projectreality {

// Adds host.pr_* to the host module and makes the stand-in modules (modules/*.py) importable.
void initializePython(_object* hostModule);

// Prints the pending Python exception to the log, each one once, and leaves it pending.
void reportPythonError(const char* where);

// What the scripts print; shown with BF2_PR_TRACE=1.
void scriptOutput(const std::string& text);

// Whether this is an address of the local network, written as four numbers. Only such games are joined: the mod's
// own servers are for its own client and accounts.
bool localNetwork(const std::string& address);

// A level starts loading: fills the HUD's layer title ("Gaza - Co-Op Infantry") from the level's own description
// file, and tells the HUD whether its "no launcher" cover is due (not in a game this program hosts or a LAN game).
void startLevel(const std::string& level, const std::string& gameMode, int size, bool hosted);

}}}}
#endif
