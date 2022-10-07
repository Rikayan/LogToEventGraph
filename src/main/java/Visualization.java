import org.json.JSONObject;
import org.neo4j.driver.*;

import java.awt.*;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.logging.Level;

public class Visualization extends Configuration {
    private String q;
    private File htmlFile = null;

    Visualization() {
        String qForm = "match(n : Log) match (n)-[r]->(e1) WHERE e1.EntityType=\\\"%s\\\" " +
                "WITH n, r, e1 " +
                "LIMIT 1  " +
                "match (e1)-[lle:LE_E]->(elle) " +
                "match (elle)<-[lle2]-(e3)-[corr2]->(en2:Entity) " +
                "match (e1)-[corr]->(en:Entity) " +
                "MATCH (e1)-[df]->(e2:LEvent)  " +
                "RETURN n, r, e1,  " +
                "    lle, elle, lle2, e3, corr2, en2,  " +
                "    corr, en,  " +
                "    df, e2";
        q = String.format(qForm, "change");
        try {
            Connection connPSQL = DriverManager.getConnection("jdbc:postgresql://localhost:" + pgsql_port + "/" +
                    dbName, props);
            q = "";
            Statement stat = connPSQL.createStatement();
            List<String> tNames = getTableNames(stat);
            stat.close();
            connPSQL.close();
            for(String tName : tNames)
                q += String.format(qForm, tName) + " UNION ";
            q = q.substring(0, q.length() - 7);
        } catch (SQLException e) {
            e.printStackTrace();
        }
    }

    @Override
    public String toString() {
        return "Visualization{" +
                "Query='" + q + '\'' +
                '}';
    }

    public void createPage() {

        JSONParsing reader = new JSONParsing(jsonConfigFile);
        JSONObject dbSettings = reader.getObj().getJSONObject("connection").getJSONObject("neo4j");

        Driver driver = GraphDatabase.driver(dbSettings.getString("jdbc"),
                AuthTokens.basic(dbSettings.getString("user"), dbSettings.getString("password")),
                Config.builder().withLogging(Logging.javaUtilLogging(Level.ALL)).build());
        try(Session session = driver.session()) {
            session.run("MATCH (n:Event) SET n.color=\"#57f542\"");
        }
        driver.close();
        String index = "<!doctype html>\n" +
                "<html lang=\"en\">\n" +
                "<head>\n" +
                "    <title>Query : " + q + "</title>\n" +
                "    <style>\n" +
                "        html, body {\n" +
                "            font: 16pt arial;\n" +
                "        }\n" +
                "\n" +
                "        #viz {\n" +
                "            width: 900px;\n" +
                "            height: 700px;\n" +
                "            border: 1px solid lightgray;\n" +
                "            font: 22pt arial;\n" +
                "        }\n" +
                "    </style>\n";
        String jQScript = "<script\n" +
                "            src=\"https://code.jquery.com/jquery-3.2.1.min.js\"\n" +
                "            integrity=\"sha256-hwg4gsxgFZhOsEEamdOYGBf13FyQuiTwlAQgxVSNgt4=\"\n" +
                "            crossorigin=\"anonymous\"></script>";
        String indexEnd = "</head>\n" +
                "<body onload=\"draw()\">\n" +
                "<div id=\"viz\"></div>\n" +
                "<p id=\"cypherResult\"></p>\n" +
                "</body>\n" +
                "Cypher query: <textarea rows=\"4\" cols=50 id=\"cypher\"></textarea><br>\n" +
                "<input type=\"submit\" value=\"Submit\" id=\"reload\">\n" +
                "<input type=\"submit\" value=\"Stabilize\" id=\"stabilize\">";
        String scriptDraw = "<script type=\"text/javascript\">\n" +
                "\n" +
                "    let neoViz;\n" +
                "\n" +
                "    function draw() {\n" +
                "        const config = {\n" +
                "            containerId: \"viz\",\n" +
                "            neo4j: {\n" +
                String.format("                serverUrl: \"%s\",\n", dbSettings.getString("jdbc")) +
                String.format("                serverUser: \"%s\",\n", dbSettings.getString("user")) +
                String.format("                serverPassword: \"%s\",\n", dbSettings.getString("password")) +
                "            }, \n" +
                "            labels: {\n" +
                "                Entity: {\n" +
                "                    label: \"EntityType\",\n" +
                "                    group: \"EntityType\",\n" +
                "                    [NeoVis.NEOVIS_ADVANCED_CONFIG]: {\n" +
                "                        cypher: {\n" +
                "                            value: 'MATCH (n) WHERE id(n) = $id RETURN n.EntityType, n.IDraw',\n" +
                "                        }," +
                "                        function: {\n" +
                "                            title: NeoVis.objectToTitleHtml, \n" +
                "                        }\n" +
                "                    }\n" +
                "                }, \n" +
                "                LEvent: {\n" +
                "                    label: \"Activity\",\n" +
                "                    group: \"EntityType\",\n" +
                "                    [NeoVis.NEOVIS_ADVANCED_CONFIG]: {\n" +
                "                        cypher: {\n" +
                "                            value: 'MATCH (n) WHERE id(n) = $id RETURN n.IDraw',\n" +
                "                        }," +
                "                        function: {\n" +
                "                            title: NeoVis.objectToTitleHtml, \n" +
                "                        }\n" +
                "                    }\n" +
                "                }, \n" +
                "                Event: {\n" +
                "                    color: \"color\",\n" +
                "                    [NeoVis.NEOVIS_ADVANCED_CONFIG]: {\n" +
                "                        cypher: {\n" +
                "                            value: 'MATCH (n) WHERE id(n) = $id RETURN n.IDraw',\n" +
                "                        }," +
                "                        function: {\n" +
                "                            title: NeoVis.objectToTitleHtml, \n" +
                "                        }\n" +
                "                    }\n" +
                "                }, \n" +
                "                Log: {\n" +
                "                    label: \"ID\", \n" +
                "                    font:  {\n" +
                "                               size: \"14pt\"\n" +
                "                           }\n" +
                "                }, \n" +
                "                TempLEvent: {\n" +
                "                    label: \"commonID\",\n" +
                "                    group: \"EntityType\",\n" +
                "                    [NeoVis.NEOVIS_ADVANCED_CONFIG]: {\n" +
                "                        cypher: {\n" +
                "                            value: 'MATCH (n) WHERE id(n) = $id RETURN n.IDraw',\n" +
                "                        }," +
                "                        function: {\n" +
                "                            title: NeoVis.objectToTitleHtml, \n" +
                "                        }\n" +
                "                    }\n" +
                "                }\n" +
                "            },\n" +
                "            relationships: {\n" +
                "                E_EN: {width: \"1\", color: \"black\"}, DF: {width: \"2\", color: \"green\"}, L_E: {color: \"red\", width: \"4\"}\n, " +
                "                LE_E: {\n" +
                "                       label: \"entityType\", color: \"entityType\"\n" +
                "                    }\n" +
                "            },\n" +
                "            initialCypher: \"" + q + "\"\n" +
                "        };\n" +
                "\n" +
                "        neoViz = new NeoVis.default(config);\n" +
                "        neoViz.render();\n" +
                "    }\n" +
                "</script>";

        File dir = new File(neo4JOutputLoc);
        if (!dir.exists()) {
            boolean mkdir = dir.mkdir();
            if (!mkdir)
                logger.log(Level.SEVERE, "Unknown reason - couldn't create Neo4J output directory");
        }

        File neo4Jsrc = new File(neo4JOutputLoc + "//neo4jInfo.js");
        File neovissrc = new File(neo4JOutputLoc + "//neovis.js");
        File neovismapsrc = new File(neo4JOutputLoc + "//neovis.js.map");
        if(!neo4Jsrc.exists()) {
            try (InputStream in = new URL("https://unpkg.com/neovis.js@2.0.2/dist/neovis.js").openStream()) {
                Files.copy(in, Paths.get(neo4Jsrc.getCanonicalPath()));
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
        if(!neovissrc.exists()) {
            try (InputStream in = new URL("https://raw.githubusercontent.com/neo4j-contrib/neovis.js/master/dist/neovis.js").openStream()) {
                Files.copy(in, Paths.get(neovissrc.getCanonicalPath()));
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
        if(!neovismapsrc.exists()) {
            try (InputStream in = new URL("https://raw.githubusercontent.com/neo4j-contrib/neovis.js/master/dist/neovis.js.map").openStream()) {
                Files.copy(in, Paths.get(neovismapsrc.getCanonicalPath()));
            } catch (IOException e) {
                e.printStackTrace();
            }
        }

        String scriptNeo = "<script src=\"" + neo4Jsrc.getName() + "\"></script>\n";
        String scriptRel = "<script>\n" +
                "\t$(\"#reload\").click(function () {\n" +
                "\n" +
                "\t\tlet cypher = $(\"#cypher\").val();\n" +
                "\n" +
                "\t\tif (cypher.length > 3) {\n" +
                "\t\t\tneoViz.renderWithCypher(cypher);\n" +
                "\t\t} else {\n" +
                "\t\t\tconsole.log(\"reload\");\n" +
                "\t\t\tneoViz.reload();\n" +
                "\n" +
                "\t\t}\n" +
                "\n" +
                "\tdocument.getElementById(\"cypherResult\").innerHTML = cypher\n" +
                "\t\n});\n" +
                "\n" +
                "\t$(\"#stabilize\").click(function () {\n" +
                "\t\tneoViz.stabilize();\n" +
                "\t})\n" +
                "\n" +
                "</script>";
        String indexAll = index + scriptNeo + jQScript + scriptDraw + indexEnd + scriptRel + "</html>";
        try {
            htmlFile = new File(neo4JOutputLoc + "/index.html");
            FileWriter writer = new FileWriter(htmlFile, false);
            writer.write(indexAll);
            writer.close();
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    public void showPage() {
        if (htmlFile == null) {
            logger.log(Level.SEVERE, "HTML File was not created before attempting to show it!");
            System.err.println("ERROR : See log for details!");
        } else {
            try {
                Desktop.getDesktop().browse(htmlFile.toURI());
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
    }
}
