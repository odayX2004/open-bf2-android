# Stand-in for sqlite3: Project Reality keeps server ban lists and round statistics in databases, which a local game
# has no use for. Statements are accepted and forgotten; a query finds nothing, a PRAGMA is 0.
class Error(Exception):
    pass


class DatabaseError(Error):
    pass


class IntegrityError(DatabaseError):
    pass


class OperationalError(DatabaseError):
    pass


Row = tuple
PARSE_DECLTYPES = 1
PARSE_COLNAMES = 2


class Cursor(object):
    lastrowid = 0
    rowcount = 0
    description = None

    def __init__(self):
        self._rows = []

    def execute(self, sql, parameters=()):
        words = sql.split()
        self._rows = [(0,)] if words and words[0].upper() == 'PRAGMA' and '=' not in sql else []
        return self

    def executemany(self, sql, parameters):
        self._rows = []
        return self

    executescript = execute

    def fetchone(self):
        return self._rows.pop(0) if self._rows else None

    def fetchall(self):
        rows, self._rows = self._rows, []
        return rows

    fetchmany = lambda self, size=1: self.fetchall()

    def __iter__(self):
        return iter(self.fetchall())

    def close(self):
        pass


class Connection(object):
    row_factory = text_factory = isolation_level = None

    def cursor(self):
        return Cursor()

    def execute(self, sql, parameters=()):
        return Cursor().execute(sql, parameters)

    def commit(self):
        pass

    rollback = close = commit

    def __enter__(self):
        return self

    def __exit__(self, *args):
        return False


def connect(*args, **kwargs):
    return Connection()
