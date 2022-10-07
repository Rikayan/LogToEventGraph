import org.jetbrains.annotations.NotNull;
import org.json.JSONArray;
import org.json.JSONObject;
import org.neo4j.driver.Driver;
import org.neo4j.driver.*;

import java.io.*;
import java.sql.*;
import java.util.*;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public class Transform extends Configuration implements AutoCloseable {
    //    public String dataSource;
    private final Connection connPSQL;

    private final JSONObject connSettings;
    private final Statement statement;
    private final Statement queryStatement;
    private final Pattern fkTextPattern;
    private final Logger logger_neo4j;
    private final Map<String, JSONObject> entities;
    private Driver driver = null;
    private ResultSet resultSet;

    public Transform() throws SQLException {
        JSONParsing parser = new JSONParsing(jsonConfigFile);
        JSONObject bpi14eer = parser.getObj();
        connSettings = bpi14eer.getJSONObject("connection").getJSONObject("neo4j");

        connPSQL = DriverManager.getConnection("jdbc:postgresql://localhost:" + pgsql_port + "/" +
                dbName, props);

        JSONArray ENT = bpi14eer.getJSONArray("entity");
        entities = new HashMap<>();
        ENT.forEach(ent -> entities.put(((JSONObject) ent).getString("label")
                .toLowerCase(Locale.ROOT).replaceAll("_", ""), (JSONObject) ent));

        logger_neo4j = Logger.getLogger(bpi14eer.getJSONObject("log").getString("name"));

        statement = connPSQL.createStatement();
        queryStatement = connPSQL.createStatement();

        fkTextPattern = Pattern.compile(
                "FOREIGN KEY \\(([a-zA-Z0-9_]*)\\) REFERENCES ([a-zA-Z0-9_]*)\\(([a-zA-Z0-9_]*)\\)");
    }

    private File[] createCSVsForNeo4J() throws SQLException, IOException {
        // Create directory to store files, if not already present
        List<String> tableNames = getTableNames(queryStatement);
        File[] outs = new File[tableNames.size() + 2];
        File directory = new File(neo4JInputLoc);
        outs[0] = directory;
        int curOutIdx = 1;
        if (!directory.exists()) {
            boolean mkdir = directory.mkdir();
            if (!mkdir) {
                logger.log(Level.SEVERE, "Unknown reason - no folder could be created for Neo4J Input CSVs!");
            }
        }

        // Ensure cross-tab can be used
        statement.executeUpdate("CREATE EXTENSION IF NOT EXISTS tablefunc;");

        for (String tName : tableNames) {
            File csvOut = new File(Configuration.neo4JInputLoc + "/" + tName + ".csv");
            if (!csvOut.exists()) {
                boolean newFile = csvOut.createNewFile();
                if (!newFile) {
                    logger.info("Unknown reason - Couldn't create new csv file for Neo4j input for " + tName + " table");
                }
            }
            outs[curOutIdx] = csvOut;
            curOutIdx += 1;
            if (csvOut.length() > 0)
                continue;
            final List<String> attributes = getTableAttributes(tName).stream().sorted().collect(Collectors.toList());
            resultSet = queryStatement.executeQuery("SELECT * " +
                    "FROM crosstab(" +
                    "$$SELECT N.id, A.aName, A.aVal " +
                    "FROM rNodes AS N " +
                    "INNER JOIN rAttributes AS A ON N.ID = A.ID " +
                    "WHERE N.LABEL = '" + tName + "' " +
                    "ORDER BY 1,2$$)" +
                    "AS ct (\"idsub\" int, " + attributes.stream().map(s -> "\"" + s + "\" text").collect(Collectors.joining(", ")) + ");");
            int nAttributes = attributes.size();
            try (PrintWriter pw = new PrintWriter(new FileOutputStream(csvOut, false))) {
                String[] headers = new String[nAttributes + 2];
                headers[0] = ":ID";
                for (int i = 0; i < nAttributes; i++)
                    headers[i + 1] = attributes.get(i);
                headers[nAttributes + 1] = ":LABEL";
                pw.println(convertToCSV(headers));
                while (resultSet.next()) {
                    String[] attr = new String[nAttributes + 2];
                    for (int i = 0; i <= nAttributes; i++) {
                        attr[i] = resultSet.getString(i + 1);
                        if (attr[i] == null)
                            attr[i] = "null";
                    }
                    attr[nAttributes + 1] = tName;
                    pw.println(convertToCSV(attr));
                }
            }
            resultSet.close();
        }
        File relFile = new File(Configuration.neo4JInputLoc + "/relationships.csv");
        outs[curOutIdx] = relFile;
        if (relFile.exists() && relFile.length() > 0)
            return outs;
        resultSet = queryStatement.executeQuery("SELECT sourceid, destid, r1.label, r2.label FROM rRels " +
                "INNER JOIN rNodes r1 ON r1.id=sourceid " +
                "INNER JOIN rNodes r2 ON r2.id=destid;");
        try (PrintWriter pw = new PrintWriter(relFile)) {
            pw.println(convertToCSV(new String[]{":START_ID", ":END_ID", ":Type"}));
            while (resultSet.next()) {
                pw.println(convertToCSV(new String[]{resultSet.getString(1),
                        resultSet.getString(2),
                        resultSet.getString(3) + "-" + resultSet.getString(4)}));
            }
        }
        resultSet.close();
        return outs;
    }

    public void doTransform() throws SQLException, IOException {
        if (connPSQL != null) {
            driver = GraphDatabase.driver(connSettings.getString("jdbc"),
                    AuthTokens.basic(connSettings.getString("user"), connSettings.getString("password")),
                    Config.builder().withLogging(Logging.javaUtilLogging(Level.ALL)).build());
            try(Session session = driver.session()) {
                if(session.run("MATCH (n) RETURN count(n) LIMIT 1").next().get(0).asInt() == 0) {
                    relToLPG();
                    // Prepare output data to be used by Neo4J
                    File[] dirFiles = createCSVsForNeo4J();
                    // Import from CSV to Neo4j using Neo4j admin import
                    runAdminReport(dirFiles);
                }
            }
            LPGToEVG();
        }
    }

    private void runAdminReport(File[] dirFiles) throws IOException {
        // Shutdown neo4j server
        shutdownNeo4J();

        String command;

        if(getOSName().toLowerCase(Locale.ROOT).startsWith("windows")) {
            command = neo4JHome + "bin\\neo4j-admin.bat import --verbose --force --nodes "
                + Arrays.asList(dirFiles).subList(1, dirFiles.length - 1).stream()
                .map(file -> "\"" + file.getAbsolutePath() + "\"").collect(Collectors.joining(" ")) +
                " --relationships \"" + dirFiles[dirFiles.length - 1].getAbsolutePath() + "\"";
        } else {
             command = neo4JHome + "bin\\neo4j-admin.sh import --verbose --force --nodes "
                    + Arrays.asList(dirFiles).subList(1, dirFiles.length - 1).stream()
                    .map(file -> "\"" + file.getAbsolutePath() + "\"").collect(Collectors.joining(" ")) +
                    " --relationships \"" + dirFiles[dirFiles.length - 1].getAbsolutePath() + "\"";
        }
        logger.log(Level.INFO, "Neo4J Admin Report command : " + command);

        Process process = Runtime.getRuntime().exec(command);
        BufferedReader readerInfo = new BufferedReader(new InputStreamReader(process.getInputStream()));
        StringBuilder all = new StringBuilder();
        String line;
        while ((line = readerInfo.readLine()) != null) {
            all.append(line).append("\n");
        }
        readerInfo.close();
        logger.info("Neo4j Admin report output : " + all);

        all = new StringBuilder();
        BufferedReader errorReader = new BufferedReader(
                new InputStreamReader(process.getErrorStream()));
        while ((line = errorReader.readLine()) != null) {
            all.append(line).append("\n");
        }
        errorReader.close();
        if (all.length() > 0) {
            logger.log(Level.WARNING, all.toString());
        }

        // Start Neo4j server
        startNeo4J();
    }

    private void LPGToEVG() throws SQLException {
        // Check if EVG already exists
        List<String> tableNames;
        tableNames = getTableNames(queryStatement);

        // Create entities
        entities.forEach((label, entity) -> {
            String idCol = entity.getString("id_column").toLowerCase(Locale.ROOT);
            String cq = String.format("MATCH (n:%s)\n", label); // Cypher Query
            cq += "WITH n\n" +
                    "CREATE (node:Entity {EntityType : '" + label + "', IDLog : 'BPI14' + n." + idCol +
                    ", IDraw : n." + idCol + ", " + "LOG: '" + logger_neo4j.getName() + "', uID: '" + label +
                    "BPI14' + n." + idCol + "})\nWITH node, n\nSET node += n";
            logger.log(Level.FINER, "Command : \n" + cq);
            try (Session session = driver.session()) {
                Result r = session.run(cq);
                int numCreated = r.consume().counters().nodesCreated();
                logger.info("Created " + numCreated + " nodes for record type " + label);
            }
        });

        // Create indexes
        try (Session session = driver.session()) {
            session.run("CREATE INDEX TLEventEntIndex IF NOT EXISTS FOR (n:TempLEvent) ON (n.EntityType)");
            session.run("CREATE INDEX TLEventCombIndex IF NOT EXISTS FOR (n:TempLEvent) ON (n.originID, n.commonID)");
            session.run("CREATE INDEX TLEventCommIndex IF NOT EXISTS FOR (n:TempLEvent) ON (n.commonID)");
            session.run("CREATE INDEX LEventDrawType IF NOT EXISTS FOR (e:LEvent) ON (e.IDraw, e.EntityType)");
        }
        // Create template LEvents
        logger.log(Level.FINE, "Creating template LEvents");
        try (Session session = driver.session()) {
            for (String tName : tableNames) {
                String q = "MATCH (common : " + tName + " )\n" +
                        "CREATE (n:TempLEvent {originID : ID(common), commonID : ID(common), EntityType : \"" + tName +
                        "\", IDraw : common." + entities.get(tName).getString("id_column").toLowerCase(Locale.ROOT) +
                        "})-[s:Source]->(common)";
                logger.log(Level.FINER, "Query : " + q);
                session.run(q);
            }
        }

//         Create template LEvents for nodes related through an event
        logger.log(Level.FINE, "Create template LEvents for nodes related through an event");
        try (Session session = driver.session()) {
            for (String tName : tableNames) {
                JSONObject jo = entities.get(tName);
                if (!jo.has("event"))
                    continue;
                JSONArray relEntries = entities.get(tName).getJSONObject("event").getJSONArray("related_entities");
                for (int relEntryIdx = 0; relEntryIdx < relEntries.length(); relEntryIdx++) {
                    String relatedEntries = relEntries.getString(relEntryIdx);
                    StringBuilder matcherString = new StringBuilder(String.format("(common : %s)", tName));
                    String[] relatedEntryArray = relatedEntries.split(":");
                    for (int relatedEntryIdx = 0; relatedEntryIdx < relatedEntryArray.length - 1; relatedEntryIdx++) {
                        String toAdd = relatedEntryArray[relatedEntryIdx].strip().toLowerCase(Locale.ROOT).replaceAll("[ _]", "");
                        if (toAdd.charAt(0) == '<')
                            matcherString.append(String.format("<--(:%s)", toAdd.substring(1)));
                        else if (toAdd.charAt(0) == '>')
                            matcherString.append(String.format("-->(:%s)", toAdd.substring(1)));
                        else
                            throw new InputMismatchException("Expected '<' or '>' direction specified, got " +
                                    toAdd.charAt(0) + " instead for entity " + tName + " and relatedEntries '" + relatedEntries + "'");
                    }
                    String toAdd = relatedEntryArray[relatedEntryArray.length - 1].strip().toLowerCase(Locale.ROOT)
                            .replaceAll("[ _]", "");
                    String relType = toAdd.substring(1);
                    if (toAdd.charAt(0) == '<')
                        matcherString.append(String.format("<--(related:%s)", relType));
                    else if (toAdd.charAt(0) == '>')
                        matcherString.append(String.format("-->(related:%s)", relType));
                    else
                        throw new InputMismatchException("Expected '<' or '>' direction specified, got " +
                                toAdd.charAt(0) + " instead for entity " + tName + " and relatedEntries '" + relatedEntries + "'");
                    String query = "MATCH " + matcherString + "\n" +
                            "MERGE (n : TempLEvent { originID : ID(related) , commonID: ID(common) })\n" +
                            String.format("ON CREATE SET n.EntityType=\"%s\"\n", relType) +
                            "ON CREATE SET n.IDraw=related." +
                            entities.get(relType).getString("id_column").toLowerCase(Locale.ROOT);
                    logger.log(Level.FINER, "Query\n" + query);
                    session.run(query);
                }
            }
        }

        logger.log(Level.FINE, "Creating LEvent and Event nodes, and linking them");

        try (Session session = driver.session()) {
            for (String tName : tableNames) {
                JSONObject entity = entities.get(tName);
                if (!entity.has("event"))
                    continue;
                JSONArray eventDefinitions = entity.getJSONObject("event").getJSONArray("create_from");
                for (int i = 0; i < eventDefinitions.length(); i++) {
                    JSONObject ed = eventDefinitions.getJSONObject(i);
                    String start = ed.getString("start_column").toLowerCase(Locale.ROOT).replaceAll("_", "");
                    String activity = ed.getString("activity").toLowerCase(Locale.ROOT).replaceAll("_", "");

                    String query = "MATCH (temp:TempLEvent {EntityType : '" + tName + "' })-->(source)\n" +
                            "WHERE '" + start + "' in keys(source) AND source." + start + " IS NOT NULL AND " +
                            "source." + start + "<>\"null\"\n" +
                            "MATCH(t:TempLEvent {commonID: temp.commonID})\n" +
                            "WITH temp, source, t\n" +
                            "CREATE (levent : LEvent)\n" +
                            "SET levent = t\n" +
                            "SET levent.Activity = '" + activity + "'\n" +
                            "SET levent.Start = source." + start + "\n" +
                            "SET levent.End = source." + start + "\n" +
                            "WITH temp, collect(levent) AS levents\n" +
                            "CREATE (ev:Event)\n" +
                            "WITH ev, levents\n" +
                            "UNWIND levents AS levent\n" +
                            "WITH ev, levent\n" +
                            "CREATE (levent)-[ec : LE_E { entityType : levent.entityType }]->(ev)";
                    logger.log(Level.FINER, "Query : \n" + query);

                    session.run(query);
                }
            }
        }

        try (Session session = driver.session()) {
            session.run("MATCH (ev:LEvent)\n" +
                    "MATCH (en:Entity {IDraw:ev.IDraw, EntityType:ev.EntityType })\n" +
                    "CREATE (ev)-[r:E_EN]->(en)\n" +
                    "SET r.EntityType = en.EntityType");
        }

        logger.log(Level.INFO, "Added CORR edges");

        try (Session session = driver.session()) {
            session.run("MATCH (n:Entity)\n" +
                    "MATCH (n)-[]-( ev )\n" +
                    "WITH n, ev as nodes ORDER BY ev.Start , ev.commonID\n" +
                    "WITH n, collect(nodes) as nodeList\n" +
                    "WITH n, apoc.coll.pairsMin(nodeList) as pairs\n" +
                    "UNWIND pairs as pair\n" +
                    "WITH n, pair[0] as first , pair[1] as second\n" +
                    "CREATE (first)-[df:DF]->(second)");
        }
        try (Session session = driver.session()) {
            session.run("CREATE (l:Log {ID:'" + logger_neo4j.getName() + "'})" +
                    "WITH l\n" +
                    "MATCH (e:LEvent)\n" +
                    "CREATE (l)-[r:L_E]->(e)");
        }

        try(Session session = driver.session()) {
            session.run("MATCH (n:TempLEvent) DETACH DELETE n;");
            for(String tName : tableNames)
                session.run("MATCH (n:" + tName + ") DETACH DELETE n;");
        }
    }

    private void relToLPG() throws SQLException {
        // Create node and attribute tables
        int maxNameLength = 63;
        statement.executeUpdate("CREATE TABLE IF NOT EXISTS rNodes (" +
                "id SERIAL, " +
                "label VARCHAR(" + maxNameLength + "), " +
                "PRIMARY KEY (id));");
        statement.executeUpdate("CREATE TABLE IF NOT EXISTS rAttributes (" +
                "id SERIAL REFERENCES rNodes(id), " +
                "aName VARCHAR(" + maxNameLength + "), " +
                "aVal text, " +
                "PRIMARY KEY (id, aName));");

        // Populate node table
        List<String> toProcess = getTableNames(queryStatement);
        if (!PreProcess.checkIfEmpty("rNodes", connPSQL)) {
            ResultSet rs = statement.executeQuery("SELECT distinct(n.label) FROM rNodes AS n");
            while(rs.next())
                toProcess.remove(rs.getString(1));
            rs.close();
        }
        if (!toProcess.isEmpty()) {
            // Get list of tables in database
            for (String tableName : getTableNames(queryStatement)) {
                int tbSize = getTableSize(tableName, connPSQL);
                final List<String> attributes = getTableAttributes(tableName);
                logger.info("Table name " + tableName);
                logger.info("Table size " + tbSize);
                logger.info("Attributes " + attributes.toString());

                if (tbSize > 0) {
                    String insQuery = "WITH ins AS \n" +
                            "(\n" +
                            "INSERT INTO rNodes(label) VALUES \n" +
                            ("('" + tableName + "'), ").repeat(tbSize - 1) + "('" + tableName + "')\n" +
                            "ON CONFLICT DO NOTHING \n" +
                            "RETURNING id AS node_id) \n" +
                            "INSERT INTO rAttributes\n" +
                            attributes.stream().map(attr -> "SELECT node_id, '" + attr + "', CAST(" + attr + " AS text)\n" +
                                    "FROM (SELECT node_id, row_number() OVER () AS rn FROM ins) x \n" +
                                    "JOIN (SELECT " + attr + ", row_number() OVER () AS rn FROM \n" + tableName +
                                    ") y USING (rn)").collect(Collectors.joining("\nUNION\n"));
                    logger.log(Level.INFO, insQuery.replaceAll("\\('[a-zA-Z0-9_]+'\\), ",
                            ""));
                    statement.executeUpdate(insQuery);
                }
            }
        }
        PreProcess.showTable("rNodes", connPSQL);
        PreProcess.showTable("rAttributes", connPSQL);
        // Find foreign-key attribute pairs
        List<String> tableNames = getTableNames(queryStatement);
        Map<TBPair, Map<String, String>> CFK = new HashMap<>(tableNames.stream()
                .flatMap(str1 -> tableNames.stream().map(str2 -> new TBPair(str1, str2)))
                .collect(Collectors.toMap(Function.identity(), keyVal -> new HashMap<>())));
        resultSet = queryStatement.executeQuery("SELECT conrelid::regclass AS table_name, pg_get_constraintdef(oid)  " +
                "FROM   pg_constraint " +
                "WHERE  contype = 'f' " +
                "AND    connamespace = 'public'::regnamespace    " +
                "ORDER  BY conrelid::regclass::text, contype DESC;");
        while (resultSet.next()) {
            String sourceT = resultSet.getString("table_name");
            if (sourceT.equalsIgnoreCase("rattributes") || sourceT.equalsIgnoreCase("rnodes") ||
                    sourceT.equalsIgnoreCase("rRels"))
                continue;
            String fkText = resultSet.getString("pg_get_constraintdef");
            String[] retValues = getFKFromText(fkText);
            TBPair toCheck = new TBPair(sourceT, retValues[0]);
            CFK.get(toCheck).put(retValues[1], retValues[2]);
        }
        CFK.values().removeIf(Map::isEmpty);
        // Add rRels from CFK
        if (!exists("rRels", connPSQL) || PreProcess.checkIfEmpty("rRels", connPSQL)) {
            statement.executeUpdate("DROP TABLE IF EXISTS rRels;");
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS rRels (" +
                    "sourceID INTEGER, " +
                    "destID INTEGER, " +
                    "PRIMARY KEY(sourceID, destID))");
            Set<Map.Entry<TBPair, Map<String, String>>> CFKSet = CFK.entrySet();
            CFKSet.forEach(pairKeyEntry -> {
                TBPair tbpair = pairKeyEntry.getKey();
                Map<String, String> fks = pairKeyEntry.getValue();
                try {
                    List<Map.Entry<String, String>> initialList = new ArrayList<>(fks.entrySet());

                    Map<String, Integer> uniqueValues = new HashMap<>();
                    for (Map.Entry<String, String> entry : initialList) {
                        uniqueValues.put(entry.getValue(), uniqueValues.getOrDefault(entry.getValue(), -1) + 1);
                    }
                    List<List<Map.Entry<String, String>>> uniqueLists = new ArrayList<>();
                    uniqueLists.add(initialList);
                    for (int i = 0; i < Collections.max(uniqueValues.values()); i++)
                        uniqueLists.add(new ArrayList<>());
                    for (String unVal : uniqueValues.keySet()) {
                        List<Map.Entry<String, String>> collect = initialList.stream().
                                filter(entry -> entry.getValue().equals(unVal)).collect(Collectors.toList());
                        for (int j = 1; j < collect.size(); j++) {
                            Map.Entry<String, String> entry = collect.get(j);
                            uniqueLists.get(0).remove(Map.entry(entry.getKey(), unVal));
                            uniqueLists.get(j).add(entry);
                        }
                    }
                    logger.log(Level.FINE, "Pivoting Nodes");
                    for (List<Map.Entry<String, String>> singleList : uniqueLists) {
                        String sqlComm = "WITH joinableColumns AS (" + "SELECT DISTINCT " + singleList.stream().map(keyPair -> "CAST(sourceTable." +
                                        keyPair.getKey() + " AS text)").
                                collect(Collectors.joining(", ")) +
                                " " + String.format("\nFROM %s AS sourceTable INNER JOIN %s AS targetTable ",
                                tbpair.getTable_i(), tbpair.getTable_j()) +
                                "ON " + singleList.stream().map(fkpair -> "sourceTable." + fkpair.getKey() + " = " + "targetTable." + fkpair.getValue()).
                                collect(Collectors.joining(" AND ")) +
                                "), \n" + "sourceNodes AS (" + "SELECT n.id AS id, p.aname AS pkey, p.aval AS pvalue\n" + "FROM rNodes as n\n" + "INNER JOIN rAttributes AS p\n" + "ON n.id = p.id " + "AND (" + singleList.stream().map(keyPair -> "p.aname = '" + keyPair.getKey() + "'").collect(
                                Collectors.joining(" OR ")) +
                                ") " + "AND n.label = '" + tbpair.getTable_i() + "'), \n" + "targetNodes AS (\n" + "SELECT n.id AS id, p.aname AS pkey, p.aval AS pvalue\n" + "FROM rNodes as n " + "INNER JOIN rAttributes AS p\n" + "ON n.id = p.id " + "AND (" + singleList.stream().map(keyPair -> "p.aname = '" + keyPair.getValue() + "'").collect(
                                Collectors.joining(" OR ")) +
                                ") " + "AND n.label = '" + tbpair.getTable_j() + "'), \n" + "pivotedSourceNodes AS (\n" + "SELECT id as sourceID, " + singleList.stream().map(keyPair ->
                                        String.format("MAX(CASE WHEN pkey ='%s' THEN pvalue END) AS %s",
                                                keyPair.getKey(), keyPair.getKey()))
                                .collect(Collectors.joining(", ")) +
                                "\n" + "FROM sourceNodes AS s\n" + "GROUP BY s.id), \n" + "pivotedTargetNodes AS (\n" + "SELECT id as targetID, " + singleList.stream().map(keyPair ->
                                        String.format("MAX(CASE WHEN pkey ='%s' THEN pvalue END) AS %s",
                                                keyPair.getValue(), keyPair.getValue()))
                                .collect(Collectors.joining(", ")) +
                                "\n" + "FROM targetNodes AS t\n" + "GROUP BY t.id), \n" + "joinedSourceNodes AS (\n" + "SELECT s.sourceID, " + singleList.stream().map(keyPair -> "s." + keyPair.getKey()).
                                collect(Collectors.joining(", ")) +
                                "\n" + "FROM pivotedSourceNodes AS s " + "INNER JOIN joinableColumns AS j\n" + "ON " + singleList.stream().map(keyPair -> "s." + keyPair.getKey() + " = " + "j." + keyPair.getKey()).
                                collect(Collectors.joining(" AND ")) +
                                ")\n" + "SELECT s.sourceID , t.targetID\n" + "FROM joinedSourceNodes AS s " + "LEFT JOIN pivotedTargetNodes AS t\n" + "ON " + singleList.stream().map(keyPair -> "s." + keyPair.getKey() + " = " + "t." + keyPair.getValue()).
                                collect(Collectors.joining(" AND "));
                        logger.info(sqlComm);
                        Statement statement1 = connPSQL.createStatement();
                        logger.log(Level.FINE, sqlComm);
                        ResultSet rs = statement1.executeQuery(sqlComm);
                        StringBuilder inString = new StringBuilder("INSERT INTO rRels VALUES ");
                        boolean empty = true;
                        while (rs.next()) {
                            empty = false;
                            String v1 = rs.getString(1);
                            if (rs.wasNull())
                                throw new SQLException("Null value returned for source nodes of command\n" + sqlComm);
                            String v2 = rs.getString(2);
                            if (rs.wasNull())
                                throw new SQLException("Null value returned for target nodes of command\n" + sqlComm);
                            inString.append('(').append(v1).append(',').append(v2).append("), ");
                        }
                        statement1.close();
                        if (!empty) {
                            inString = new StringBuilder(inString.substring(0, inString.length() - 2) + " ON CONFLICT DO NOTHING;");
                            statement.executeUpdate(inString.toString());
                            rs.close();
                        }
                    }
                } catch (SQLException e) {
                    e.printStackTrace();
                    System.exit(1);
                }
            });
        }
    }

    private String @NotNull [] getFKFromText(String fkText) throws InputMismatchException {
        String[] info = new String[3];
        Matcher m = fkTextPattern.matcher(fkText);
        if (m.find()) {
            if (m.groupCount() == 3) {
                info[0] = m.group(2);
                info[1] = m.group(1);
                info[2] = m.group(3);
                return info;
            }
        }
        throw new InputMismatchException("Expected pattern \"" + fkTextPattern +
                "\"\n\t, got text \"" + fkText + "\" instead.");
    }

    private List<String> getTableAttributes(String name) throws SQLException {
        Statement statement = connPSQL.createStatement();
        ResultSet resultSet = statement.executeQuery("SELECT * FROM " + name + " WHERE false;");
        final String[] attributes;

        ResultSetMetaData resultSetMetaData = resultSet.getMetaData();
        attributes = new String[resultSetMetaData.getColumnCount()];
        for (int i = 0; i < attributes.length; i++) {
            attributes[i] = resultSetMetaData.getColumnName(i + 1);
        }

        resultSet.close();
        statement.close();
        return List.of(attributes);
    }

    @Override
    public void close() throws Exception {
        if (resultSet != null)
            resultSet.close();
        if (queryStatement != null)
            queryStatement.close();
        if (statement != null)
            statement.close();
        if (connPSQL != null)
            connPSQL.close();
        if (driver != null)
            driver.close();
    }
}

class TBPair implements Serializable {
    private final String table_i;
    private final String table_j;

    public TBPair(String table_i, String table_j) {
        this.table_i = table_i;
        this.table_j = table_j;
    }

    public String getTable_i() {
        return table_i;
    }

    public String getTable_j() {
        return table_j;
    }

    @Override
    public String toString() {
        return "TBPair(" +
                '\'' + table_i + '\'' +
                ", '" + table_j + '\'' +
                ')';
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof TBPair)) return false;
        TBPair tbPair = (TBPair) o;
        return table_i.equals(tbPair.table_i) && table_j.equals(tbPair.table_j);
    }

    @Override
    public int hashCode() {
        return Objects.hash(table_i, table_j);
    }
}