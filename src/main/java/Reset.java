import org.apache.commons.io.FileUtils;

import java.io.File;
import java.io.IOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

public class Reset extends Configuration {
    public static void run() {
        try {
            Connection conn = DriverManager.getConnection("jdbc:postgresql://localhost:" +
                    pgsql_port + "/" + dbName, props);
            Statement stat = conn.createStatement();
            stat.executeUpdate("DROP SCHEMA public CASCADE");
            stat.executeUpdate("CREATE SCHEMA public");
            stat.close();

            shutdownNeo4J();


            File[] f = new File[]{new File(neo4JHome + "data\\transactions\\neo4j"),
                    new File(neo4JHome + "data\\databases\\neo4j"),
                    new File(neo4JInputLoc), new File(neo4JOutputLoc)};
            for (File folder : f) {
                FileUtils.deleteDirectory(folder);
            }

            startNeo4J();

        } catch (SQLException | IOException e) {
            e.printStackTrace();
        }

    }
}
