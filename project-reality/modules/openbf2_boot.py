# Run once after Python has started: makes the stand-in modules (openbf2_modules, name -> source) importable, ahead of
# the files of the mod. "game.realitymemory" replaces the module of that name inside the mod's game package.
import imp
import sys


class _StandIns(object):
    def __init__(self, sources):
        self.sources = sources

    def find_module(self, fullname, path=None):
        return self if fullname in self.sources else None

    def load_module(self, fullname):
        module = sys.modules.get(fullname)
        if module is None:
            module = sys.modules[fullname] = imp.new_module(fullname)
        module.__file__ = '<openbf2>/%s.py' % fullname
        module.__loader__ = self
        module.__package__ = fullname.rpartition('.')[0]
        try:
            exec compile(self.sources[fullname], module.__file__, 'exec') in module.__dict__
        except:
            del sys.modules[fullname]
            raise
        return module


sys.meta_path.insert(0, _StandIns(openbf2_modules))
sys.dont_write_bytecode = True
