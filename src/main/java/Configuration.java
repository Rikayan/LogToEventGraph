import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.logging.FileHandler;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class Configuration {
    private static final String dataLocation = "C:\\Users\\Public\\Data\\", logFile = "Data/logFile.log";
    private static final String pgsql_username = "postgres", pgsql_password = "1234";
    private static String OS = null;

    static final String dbName = "bpi14_complete";
    static final int pgsql_port = 5432;
    static final Properties props = new Properties();
    static final File curStateFile = new File("Data/curState.txt");

    static final String neo4JInputLoc = "Data/neo4jInput", neo4JOutputLoc = "Output",
            jsonConfigFile = "Data/EERConfig.json", neo4JHome = "C:\\neo4j\\neo4j-community-4.4.11\\";
    static final Logger logger = Logger.getLogger("MyLog");
    static final String[] prefixes = new String[]{"DetailChange", "Detail Incident Activity", "Incident", "Detail Interaction"};

    static {
        props.setProperty("user", pgsql_username);
        props.setProperty("password", pgsql_password);
        if (!curStateFile.exists()) {
            try {
                curStateFile.createNewFile();
                try (FileWriter fw = new FileWriter(curStateFile, false)) {
                    fw.write(String.valueOf(0));
                }
            } catch (IOException e) {
                e.printStackTrace();
            }
        }

        for (int i = 0; i < 4; i++) {
            prefixes[i] = dataLocation + Configuration.prefixes[i] + ".csv";
        }

        try {
            FileHandler fh = new FileHandler(logFile);
            SimpleFormatter formatter = new SimpleFormatter();
            fh.setFormatter(formatter);
            logger.setUseParentHandlers(false);
            logger.addHandler(fh);
            fh.close();
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    public static String getOSName() {
        if (OS == null)
            OS = System.getProperty("os.name");
        return OS;
    }

    public static void startNeo4J() {
        System.out.print("Please start Neo4J, if not already started(press Enter to continue afterwards)...");
        try {
            System.in.read();
        } catch (IOException ignored) {
        }
    }

    public static void shutdownNeo4J() {
        System.out.print("Please shutdown Neo4J, if running currently(press Enter to continue afterwards)...");
        try {
            System.in.read();
        } catch (IOException ignored) {
        }
    }

    public static boolean exists(String tName, Connection connection) throws SQLException {
        Statement s = connection.createStatement();
        ResultSet rs = s.executeQuery("SELECT EXISTS (\n" +
                "   SELECT FROM information_schema.tables \n" +
                "   WHERE  table_schema = 'public'\n" +
                "   AND    table_name   = '" + tName.toLowerCase(Locale.ROOT) + "'\n" +
                "   );");
        rs.next();
        return rs.getBoolean(1);
    }

    static int getTableSize(String tableName, Connection conn) throws SQLException {
        int sz = -1;
        Statement statement = conn.createStatement();
        ResultSet resultSet = statement.executeQuery("SELECT COUNT(*) FROM " + tableName + ";");
        if (resultSet.next()) {
            sz = resultSet.getInt(1);
        }
        resultSet.close();
        statement.close();
        return sz;
    }

    static List<String> getTableNames(Statement queryStatement) throws SQLException {
        ResultSet resultSet = queryStatement.executeQuery("SELECT table_name " +
                "FROM information_schema.tables " +
                "WHERE table_schema = 'public'" +
                "ORDER BY table_name;");
        List<String> tableNames = new ArrayList<>();
        while (resultSet.next()) {
            String tableName = resultSet.getString("table_name");
            if (!tableName.equalsIgnoreCase("rNodes") &&
                    !tableName.equalsIgnoreCase("rAttributes") &&
                    !tableName.equalsIgnoreCase("rRels"))
                tableNames.add(tableName);
        }
        return tableNames;
    }

    public String escapeSpecialCharacters(String data) {
        String escapedData = data.replaceAll("\\R", " ");
        if (data.contains(",") || data.contains("\"") || data.contains("'")) {
            data = data.replace("\"", "\"\"");
            escapedData = "\"" + data + "\"";
        }
        return escapedData;
    }

    public String convertToCSV(String[] data) {
        return Stream.of(data)
                .map(this::escapeSpecialCharacters)
                .collect(Collectors.joining(","));
    }
}
