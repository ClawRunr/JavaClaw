package ai.javaclaw.agent;

import org.h2.jdbcx.JdbcConnectionPool;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;

/**
 * An in-memory H2 database that records every SQL statement prepared on it, and fails those a test
 * asks it to, as the database would.
 */
final class RecordingDataSource {

    /** Every statement prepared, in order. */
    final List<String> statements = new CopyOnWriteArrayList<>();

    /** Statements to fail with an {@link SQLException}; none by default. */
    volatile Predicate<String> failing = _ -> false;

    final DataSource dataSource;

    RecordingDataSource() {
        JdbcConnectionPool pool = JdbcConnectionPool.create("jdbc:h2:mem:recorded-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        dataSource = (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(), new Class<?>[]{DataSource.class},
                (proxy, method, args) -> {
                    Object result = invoke(pool, method, args);
                    return result instanceof Connection connection ? recording(connection) : result;
                });
    }

    /** The statements prepared so far that read or write {@code table}. */
    List<String> on(String table) {
        return statements.stream().filter(sql -> sql.toLowerCase().contains(table)).toList();
    }

    private Connection recording(Connection connection) {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    if (method.getName().startsWith("prepare") && args != null && args[0] instanceof String sql) {
                        statements.add(sql);
                        if (failing.test(sql)) {
                            throw new SQLException("Failing on purpose: " + sql);
                        }
                    }
                    return invoke(connection, method, args);
                });
    }

    private static Object invoke(Object target, java.lang.reflect.Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }
}
