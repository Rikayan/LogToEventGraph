import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.sql.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.stream.Collectors;


public final class PreProcess extends Configuration implements AutoCloseable {

    private static final List<List<List<String>>> records = new ArrayList<>(4);
    private static Connection conn;
    private static float fraction;

    public static void run() {
        run(1);
    }

    public static void run(float frac) {
        fraction = frac;
        try {
            conn = DriverManager.getConnection("jdbc:postgresql://localhost:" + pgsql_port + "/" +
                    dbName, props);

            // Load CSVs into staging tables
            loadCSVs();

            createWorkingTables();
            Set<String> chngIDs = populateAuxiliaryTables();

            // Populating incident table
            Statement populate = conn.createStatement();

            // Replace comma with period as decimal separator
            populate.executeUpdate("UPDATE IncidentStage SET HandleTimeHours = " +
                    "REPLACE(HandleTimeHours, ', ', '.');");

            Statement tempTable = conn.createStatement();
            ResultSet hoursInfo = tempTable.executeQuery("SELECT IncidentID, HandleTimeHours FROM IncidentStage;");
            Map<String, Optional<Double>> hourInfoList = new HashMap<>();
            while (hoursInfo.next()) {
                String replaced = hoursInfo.getString(2);
                if (replaced != null) {
                    replaced = replaced.replace(',', '.');
                    hourInfoList.put(hoursInfo.getString(1), Optional.of(Double.parseDouble(replaced)));
                } else {
                    hourInfoList.put(hoursInfo.getString(1), Optional.empty());
                }
            }
            tempTable.executeUpdate("CREATE TABLE IF NOT EXISTS hourIncidentTemp (" +
                    "IncidentID CHAR(9), " +
                    "hours DOUBLE PRECISION, " +
                    "PRIMARY KEY (IncidentID));");
            for (String id : hourInfoList.keySet()) {
                tempTable.executeUpdate(String.format("INSERT INTO hourIncidentTemp VALUES ('%s', %s)", id,
                        hourInfoList.get(id).isEmpty() ? "NULL" : Double.toString(hourInfoList.get(id).get())) + " ON CONFLICT DO NOTHING;");
            }
            tempTable.close();

            // Create Indexes
            populate.executeUpdate("CREATE INDEX IF NOT EXISTS IncidentIdxA ON IncidentStage(CIName_aff, CIType_aff, " +
                    "CISubtype_aff, SComp_aff)");
            populate.executeUpdate("CREATE INDEX IF NOT EXISTS IncidentIdxB ON IncidentStage(CIName_CBy, CIType_CBy, CISubtype_CBy, SComp_CBy)");
            populate.executeUpdate("CREATE INDEX IF NOT EXISTS CFItem ON ConfigurationItem(Name, Type, Subtype, SComp)");
            String[] indexQs = new String[]{
                    "CREATE INDEX IF NOT EXISTS IncidentIdx1 ON IncidentStage(CIName_aff)",
                    "CREATE INDEX IF NOT EXISTS IncidentIdx2 ON IncidentStage(CIType_aff)",
                    "CREATE INDEX IF NOT EXISTS IncidentIdx3 ON IncidentStage(CISubtype_aff)",
                    "CREATE INDEX IF NOT EXISTS IncidentIdx4 ON IncidentStage(SComp_aff)",
                    "CREATE INDEX IF NOT EXISTS IncidentIdx5 ON IncidentStage(CIName_CBy)",
                    "CREATE INDEX IF NOT EXISTS IncidentIdx6 ON IncidentStage(CIType_CBy)",
                    "CREATE INDEX IF NOT EXISTS IncidentIdx7 ON IncidentStage(CISubtype_CBy)",
                    "CREATE INDEX IF NOT EXISTS IncidentIdx8 ON IncidentStage(SComp_CBy)",
                    "CREATE INDEX IF NOT EXISTS CFItem1 ON ConfigurationItem(Name)",
                    "CREATE INDEX IF NOT EXISTS CFItem2 ON ConfigurationItem(Type)",
                    "CREATE INDEX IF NOT EXISTS CFItem3 ON ConfigurationItem(Subtype)",
                    "CREATE INDEX IF NOT EXISTS CFItem4 ON ConfigurationItem(SComp)"
            };

            for (String idxQ : indexQs)
                populate.executeUpdate(idxQ);

            if (checkIfEmpty("Incident")) {
                populate.executeUpdate("INSERT INTO Incident(IncidentID, CI_ID_aff, ServiceComponentWBS_aff, Status," +
                        "Impact, Urgency, Priority, Category, KMNumber, AlertStatus, NrReassignments, OpenTime, " +
                        "ReopenTime, ResolvedTime, CloseTime, ClosureCode, NrRelatedInteractions, RelatedInteraction, " +
                        "NrRelatedIncidents, NrRelatedChanges, RelatedChange, CI_ID_CBy, ServiceComponentWBS_CBy)" +
                        "SELECT inc.IncidentID, ci_a.id, inc.SComp_aff, inc.Status, inc.Impact, inc.Urgency, " +
                        "inc.Priority, inc.Category, inc.KMNumber, inc.AlertStatus, inc.NrReassignments, " +
                        "TO_TIMESTAMP(inc.OpenTime, 'DD/MM/YYYY HH24:MI:SS'), " +
                        "TO_TIMESTAMP(inc.ReopenTime, 'DD/MM/YYYY HH24:MI:SS'), " +
                        "TO_TIMESTAMP(inc.ResolvedTime, 'DD/MM/YYYY HH24:MI:SS'), " +
                        "TO_TIMESTAMP(inc.CloseTime, 'DD/MM/YYYY HH24:MI:SS'), " +
                        "inc.ClosureCode, inc.NrRelatedInteractions, inc.RelatedInteraction, " +
                        "inc.NrRelatedIncidents, inc.NrRelatedChanges, inc.RelatedChange, ci_b.id, inc.SComp_CBy " +
                        "FROM IncidentStage inc " +
                        "JOIN ConfigurationItem ci_a ON inc.CIName_aff = ci_a.Name AND inc.CIType_aff = ci_a.Type AND " +
                        "inc.CISubtype_aff = ci_a.Subtype AND inc.SComp_aff = ci_a.SComp " +
                        "JOIN ConfigurationItem ci_b ON inc.CIName_CBy = ci_b.Name AND inc.CIType_CBy = ci_b.Type AND " +
                        "inc.CISubtype_CBy = ci_b.Subtype AND inc.SComp_CBy = ci_b.SComp ON CONFLICT DO NOTHING;");
            }
            ResultSet r = populate.executeQuery("SELECT HandleTimeHours FROM Incident LIMIT 1;");
            if (r.next()) {
                r.getFloat(1);
                if (r.wasNull()) {
                    populate.executeUpdate("UPDATE Incident inc " +
                            "SET HandleTimeHours = hi.hours " +
                            "FROM hourIncidentTemp hi WHERE inc.IncidentID = hi.IncidentID;");
                }
            } else
                throw new SQLException();
            showTable("Incident");

            // Function to convert char to bool
            populate.executeUpdate("CREATE OR REPLACE FUNCTION char_to_bool(char) RETURNS bool AS " +
                    "$$ " +
                    "BEGIN " +
                    "RETURN $1 IN ('Y','1', 'T');" +
                    "END;" +
                    "$$" +
                    "LANGUAGE PLPGSQL;");
            populate.executeUpdate("DROP CAST IF EXISTS (char as bool);");
            populate.executeUpdate("CREATE CAST (char as bool) WITH FUNCTION char_to_bool(char) AS IMPLICIT;");

            populate.executeUpdate("CREATE INDEX IF NOT EXISTS InteractionIdx ON InteractionStage(CIName, CIType, CISubtype, " +
                    "SComp)");

            if (checkIfEmpty("Interaction")) {
                populate.executeUpdate("INSERT INTO Interaction " +
                        "SELECT inc.InteractionID, ci.id, inc.SComp, inc.Status, inc.Impact, inc.Urgency, " +
                        "inc.Priority, inc.Category, inc.KMNumber, " +
                        "TO_TIMESTAMP(inc.OpenTimeFirstTouch, 'DD/MM/YYYY HH24:MI:SS'), " +
                        "TO_TIMESTAMP(inc.CloseTime, 'DD/MM/YYYY HH24:MI:SS'), " +
                        "inc.ClosureCode, inc.FirstCallResolution, inc.HandleTimeSecs, inc.RelatedIncident " +
                        "FROM InteractionStage inc " +
                        "JOIN ConfigurationItem ci ON inc.CIName = ci.Name AND inc.CIType = ci.Type AND " +
                        "inc.CISubtype = ci.Subtype AND inc.SComp = ci.SComp " +
                        "ON CONFLICT DO NOTHING;");
            }
            showTable("Interaction");
            if (checkIfEmpty("IncidentActivity"))
                populate.executeUpdate("INSERT INTO IncidentActivity " +
                        "SELECT inc.IncidentActivityNumber, inc.IncidentID, " +
                        "TO_TIMESTAMP(inc.DateStamp, 'DD/MM/YYYY HH24:MI:SS'), " +
                        "inc.IncidentActivityType, inc.AssignmentGroup, inc.KMNumber, inc.InteractionID " +
                        "FROM IncidentActivityStage inc " +
                        "WHERE  inc.InteractionID IN (SELECT InteractionID FROM Interaction) AND " +
                        "       inc.IncidentID IN (SELECT IncidentID FROM Incident)" +
                        "ON CONFLICT DO NOTHING;");
            showTable("IncidentActivity");
            Function<String, String> dateFormatChange = s -> {
                if (s.length() == 0)
                    return "null";
                String[] date = s.split("-");
                assert (date.length == 3);
                return "'" + date[0] + "-" + new SimpleDateFormat("MMM").
                        format(Integer.parseInt(date[1])) + "-" + date[2] + "'";
            };
            // Preprocess change table
            records.set(0, records.get(0).stream().map(row -> {
                List<String> extRow = new ArrayList<>(row);
                if (row.size() < 21) {
                    extRow.addAll(Collections.nCopies(21 - row.size(), ""));
                }
                return extRow;
            }).collect(Collectors.toList()));
            if (checkIfEmpty("Change")) {
                String insertComm = "INSERT INTO Change VALUES " +
                        records.get(0).stream().filter(row -> chngIDs.contains(row.get(4))).map(row -> {
                            String last = "null";
                            if (!row.get(19).isEmpty()) {
                                last = row.get(19);
                            }
                            last = ", " + last;
                            return ("(" + String.format("'%s', '%s', %s, %s, ", row.get(4), row.get(5),
                                    (row.get(7).equals("N")) ? "false" : ((row.get(7).length() == 0) ? "null" : "true"),
                                    (row.get(8).equals("N")) ? "false" : ((row.get(8).length() == 0) ? "null" : "true")) +
                                    dateFormatChange.apply(row.get(11)) + ", " + dateFormatChange.apply(row.get(12)) +
                                    last + ")").replaceAll(", ,", ", null,");
                        }).collect(Collectors.joining(", ")) + " ON CONFLICT DO NOTHING;";
                Configuration.logger.log(Level.INFO, insertComm);
                populate.executeUpdate(insertComm);
            }
            if (checkIfEmpty("ChangeActivity")) {
                records.get(0).forEach(row -> {
                    if(chngIDs.contains(row.get(4))) {
                    String sqlBuffer = "INSERT INTO ChangeActivity(CI_ID_aff, ServiceComponentWBS_aff, " +
                            "ChangeID, RiskAssessment, PlannedStart, PlannedEnd, ActualStart, ActualEnd, " +
                            "RequestedEndDate, ChangerecordOpenTime, ChangerecordCloseTime, OriginatedFrom, " +
                            "Nr_Related_Incidents) " +
                            String.format("SELECT ci.id, '%s', '%s', '%s', %s, %s, %s, %s, %s, %s, %s, '%s', %s",
                                    row.get(3), row.get(4), row.get(6), dateFormatChange.apply(row.get(9)),
                                    dateFormatChange.apply(row.get(10)), dateFormatChange.apply(row.get(13)),
                                    dateFormatChange.apply(row.get(14)), dateFormatChange.apply(row.get(15)),
                                    dateFormatChange.apply(row.get(16)), dateFormatChange.apply(row.get(17)),
                                    row.get(18), row.get(20).isEmpty() ? "null" : row.get(20)) +
                            String.format(" FROM ConfigurationItem ci WHERE ci.Name = '%s' " +
                                            "AND ci.Type = '%s' AND ci.Subtype = '%s' AND ci.SComp = '%s' ",
                                    row.get(0), row.get(1), row.get(2), row.get(3)) +
                            "ON CONFLICT DO NOTHING;".replaceAll(", ,", ", null,");
                    Configuration.logger.log(Level.INFO, sqlBuffer);
                    try {
                        populate.executeUpdate(sqlBuffer);
                    } catch (SQLException e) {
                        System.err.println("Error : ChangeActivity insertion did not work because of the following");
                        e.printStackTrace();
                        try {
                            conn.close();
                        } catch (SQLException ex) {
                            ex.printStackTrace();
                        }
                        System.exit(0);
                    }
                }});
            }
            showTable("ChangeActivity");
            populate.executeUpdate("DROP TABLE IF EXISTS tempChng, IncidentActivityStage, IncidentStage, InteractionStage, HourIncidentTemp");
            populate.close();
            conn.close();
        } catch (SQLException e) {
            e.printStackTrace();
        }
    }

    private static Set<String> populateAuxiliaryTables() throws SQLException {
        // Create table for values in Change
        Statement standInStatement = conn.createStatement();
        standInStatement.executeUpdate("CREATE TABLE IF NOT EXISTS tempChng(" +
                "id SERIAL, " +
                "ChangeID CHAR(9), " +
                "SComp CHAR(9), " +
                "CIName CHAR(9), " +
                "CIType VARCHAR(20), " +
                "CISubtype VARCHAR(64), " +
                "PRIMARY KEY (id));");
        logger.info("Populating tempChng");
        Set<String> popList = new HashSet<>();
        if (checkIfEmpty("tempChng")) {
            for (List<String> row : records.get(0)) {
                standInStatement.executeUpdate("INSERT INTO tempChng(SComp, ChangeID, CIName, CIType, CISubtype) VALUES " +
                        "(" + String.format("'%s', '%s', '%s', '%s', '%s'", row.get(3), row.get(4), row.get(0),
                        row.get(1), row.get(2)) +
                        ");");
            }
            if (fraction < 1) {
                removeFracParts(standInStatement, popList);
            } else {
                ResultSet rs = standInStatement.executeQuery("SELECT changeID FROM tempChng");
                while(rs.next())
                    popList.add(rs.getString(1));
                rs.close();
            }
        } else {
            ResultSet rs = standInStatement.executeQuery("SELECT changeID FROM tempChng");
            while(rs.next())
                popList.add(rs.getString(1));
            rs.close();
        }
        standInStatement.close();
        Statement populate = conn.createStatement();

        logger.info("Populating SComp");
        if (checkIfEmpty("ServiceComponent"))
            populate.executeUpdate("INSERT INTO ServiceComponent " +
                    "SELECT DISTINCT SComp_aff FROM IncidentStage UNION SELECT DISTINCT SComp_CBy FROM IncidentStage " +
                    "UNION SELECT DISTINCT SComp FROM InteractionStage UNION SELECT DISTINCT SComp FROM tempChng " +
                    "ON CONFLICT DO NOTHING;");
        logger.info("Populating ConfItem");
        if (checkIfEmpty("ConfigurationItem")) {
            populate.executeUpdate("INSERT INTO ConfigurationItem(Name, Type, Subtype, SComp) " +
                    "SELECT DISTINCT CIName_aff, CIType_aff, CISubtype_aff, SComp_aff " +
                    "FROM IncidentStage " +
                    "UNION SELECT DISTINCT CIName_CBy, CIType_CBy, CISubtype_CBy, SComp_CBy " +
                    "FROM IncidentStage " +
                    "UNION SELECT DISTINCT CIName, CIType, CISubtype, SComp " +
                    "FROM InteractionStage " +
                    "UNION SELECT CIName, CIType, CISubtype, SComp " +
                    "FROM tempChng;");
        }
        logger.info("Populating AssignmentGroup");
        if (checkIfEmpty("AssignmentGroup"))
            populate.executeUpdate("INSERT INTO AssignmentGroup " +
                    "SELECT DISTINCT AssignmentGroup FROM IncidentActivityStage");
        logger.info("Populating KnowledgeDocument");
        if (checkIfEmpty("KnowledgeDocument"))
            populate.executeUpdate("INSERT INTO KnowledgeDocument " +
                    "SELECT KMNumber FROM IncidentStage UNION " +
                    "SELECT KMNumber FROM InteractionStage UNION " +
                    "SELECT KMNumber FROM IncidentActivityStage " +
                    "ON CONFLICT DO NOTHING;");
        populate.close();
        showTable("ServiceComponent");
        showTable("ConfigurationItem");
        showTable("AssignmentGroup");
        showTable("KnowledgeDocument");
        return popList;
    }

    private static void removeFracParts(Statement standInStatement, Set<String> popList) throws SQLException {
        ResultSet rs1 = standInStatement.executeQuery("SELECT count(nC) FROM " +
                "(SELECT distinct(changeID) FROM tempChng) AS nC");
        rs1.next();
        int tsz = rs1.getInt(1);
        ResultSet rs = standInStatement.executeQuery("DELETE FROM tempChng WHERE changeID NOT IN (SELECT distinct(changeID) FROM " +
                "tempChng ORDER BY changeID LIMIT " + Math.round(tsz * fraction) + ") " +
                "RETURNING changeID");
        while(rs.next())
            popList.add(rs.getString(1));
        rs.close();
    }


    private static void createWorkingTables() throws SQLException {
        Statement createTB = conn.createStatement();
        createTB.executeUpdate("CREATE TABLE IF NOT EXISTS ServiceComponent (" +
                "id CHAR(9), " +
                "PRIMARY KEY (id));"
        );
        createTB.executeUpdate("CREATE TABLE IF NOT EXISTS ConfigurationItem (" +
                "id SERIAL, " +
                "Name CHAR(9), " +
                "Type VARCHAR(20), " +
                "Subtype VARCHAR(64), " +
                "SComp CHAR(9) REFERENCES ServiceComponent(id), " +
                "PRIMARY KEY (id));");
        createTB.executeUpdate("CREATE TABLE IF NOT EXISTS AssignmentGroup ( id CHAR(8) PRIMARY KEY );");
        createTB.executeUpdate("CREATE TABLE IF NOT EXISTS KnowledgeDocument (" +
                "id CHAR(9), " +
                "PRIMARY KEY (id));");
        createTB.executeUpdate("CREATE TABLE IF NOT EXISTS Incident (IncidentID CHAR(9), " +
                "CI_ID_aff SERIAL REFERENCES ConfigurationItem ( id ), " +
                "ServiceComponentWBS_aff CHAR(9) REFERENCES ServiceComponent ( id ), " +
                "Status VARCHAR(16), " +
                "Impact SMALLINT , " +
                "Urgency VARCHAR(12) , " +
                "Priority SMALLINT , " +
                "Category VARCHAR(32), " +
                "KMNumber CHAR(9) REFERENCES KnowledgeDocument ( id ), " +
                "AlertStatus CHAR(6), " +
                "NrReassignments SMALLINT , " +
                "OpenTime TIMESTAMP , " +
                "ReopenTime TIMESTAMP , " +
                "ResolvedTime TIMESTAMP , " +
                "CloseTime TIMESTAMP    , " +
                "HandleTimeHours DOUBLE PRECISION, " +
                "ClosureCode VARCHAR(32), " +
                "NrRelatedInteractions SMALLINT, " +
                "RelatedInteraction VARCHAR(11), " +
                "NrRelatedIncidents SMALLINT, " +
                "NrRelatedChanges SMALLINT, " +
                "RelatedChange VARCHAR(11), " +
                "CI_ID_CBy SERIAL REFERENCES ConfigurationItem ( id ), " +
                "ServiceComponentWBS_CBy CHAR(9) REFERENCES ServiceComponent ( id ), " +
                "PRIMARY KEY (IncidentID));");
        createTB.executeUpdate("CREATE TABLE IF NOT EXISTS Interaction (" +
                "InteractionID CHAR(9), " +
                "CI_ID_aff SERIAL REFERENCES ConfigurationItem ( id ), " +
                "ServiceComponentWBS_aff CHAR(9) REFERENCES ServiceComponent ( id ), " +
                "Status VARCHAR(13), " +
                "Impact smallint, " +
                "Urgency VARCHAR(12), " +
                "Priority smallint, " +
                "Category VARCHAR(32), " +
                "KMNumber CHAR(9) REFERENCES  KnowledgeDocument ( id ), " +
                "OpenTimeFirstTouch TIMESTAMP, " +
                "CloseTime TIMESTAMP, " +
                "ClosureCode VARCHAR(30), " +
                "FirstCallResolution BOOLEAN, " +
                "HandleTimeSecs smallint, " +
                "RelatedIncident VARCHAR(11), " +
                "PRIMARY KEY (InteractionID));");
        createTB.executeUpdate("CREATE TABLE IF NOT EXISTS IncidentActivity (" +
                "IncidentActivityNumber CHAR(11), " +
                "IncidentID CHAR(9) REFERENCES Incident ( IncidentID ), " +
                "DateStamp TIMESTAMP, " +
                "IncidentActivityType VARCHAR(32), " +
                "AssignmentGroup CHAR (8) REFERENCES AssignmentGroup ( id ), " +
                "KMNumber CHAR(9) REFERENCES KnowledgeDocument ( id ), " +
                "InteractionID CHAR(9) REFERENCES Interaction ( InteractionID ), " +
                "PRIMARY KEY (IncidentActivityNumber));");
        createTB.executeUpdate("CREATE TABLE IF NOT EXISTS Change (" +
                "ID CHAR(9), " +
                "ChangeType VARCHAR(32), " +
                "EmergencyChange BOOLEAN, " +
                "CABApprovalNeeded BOOLEAN, " +
                "ScheduledDowntimeStart TIMESTAMP, " +
                "ScheduledDowntimeEnd TIMESTAMP, " +
                "Nr_Related_Interactions smallint, " +
                "PRIMARY KEY(ID))");
        createTB.executeUpdate("CREATE TABLE IF NOT EXISTS ChangeActivity (" +
                "ID SERIAL, " +
                "CI_ID_aff SERIAL REFERENCES ConfigurationItem ( id ), " +
                "ServiceComponentWBS_aff CHAR(9) REFERENCES ServiceComponent ( id ), " +
                "ChangeID CHAR(9) REFERENCES Change ( ID ), " +
                "RiskAssessment VARCHAR(32), " +
                "PlannedStart TIMESTAMP, " +
                "PlannedEnd TIMESTAMP, " +
                "ActualStart TIMESTAMP, " +
                "ActualEnd TIMESTAMP, " +
                "RequestedEndDate TIMESTAMP, " +
                "ChangerecordOpenTime TIMESTAMP, " +
                "ChangerecordCloseTime TIMESTAMP, " +
                "OriginatedFrom VARCHAR(16), " +
                "Nr_Related_Incidents smallint, " +
                "PRIMARY KEY(id))");
        createTB.close();
    }

    private static void showTable(String tableName) throws SQLException {
        showTable(tableName, conn);
    }

    public static void showTable(String tableName, Connection conn) throws SQLException {
        Statement show = conn.createStatement();
        ResultSet rows = show.executeQuery("SELECT * FROM " + tableName + " ORDER BY random() LIMIT 10;");
        ResultSetMetaData resultSetMetaData = rows.getMetaData();
        int columnsNumber = resultSetMetaData.getColumnCount();
        System.out.println("The table " + tableName + " has " + columnsNumber + " columns");
        for (int i = 1; i <= columnsNumber; i++) {
            if (i > 1) System.out.print(",  ");
            System.out.print(resultSetMetaData.getColumnName(i));
        }
        System.out.println();
        while (rows.next()) {
            for (int i = 1; i <= columnsNumber; i++) {
                if (i > 1) System.out.print(",  ");
                String columnValue = rows.getString(i);
                System.out.print(columnValue);
            }
            System.out.println();
        }
        System.out.println();
        show.close();
    }

    private static void loadCSVs() throws SQLException {
        for (int i = 0; i < 4; i++) {
            records.add(new ArrayList<>());
            try (BufferedReader br = new BufferedReader(new FileReader(Configuration.prefixes[i]))) {
                String line = br.readLine();
                if (line != null) {
                    String[] values;
                    while ((line = br.readLine()) != null) {
                        values = line.split(";");
                        records.get(i).add(Arrays.asList(values));
                    }
                }
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
        createStagingTables();
        populateStagingTables();
//        System.exit(1);
    }

    private static void populateStagingTables() throws SQLException {
        Statement populate = conn.createStatement();
        if (checkIfEmpty("IncidentStage")) {
            populate.executeUpdate(String.format("COPY IncidentStage(" +
                    "CIName_aff, CIType_aff, CISubtype_aff, SComp_aff, IncidentID, Status, Impact, Urgency, Priority, " +
                    "Category, KMNumber, AlertStatus, NrReassignments, OpenTime, ReopenTime, ResolvedTime, CloseTime, " +
                    "HandleTimeHours, ClosureCode, NrRelatedInteractions, RelatedInteraction, NrRelatedIncidents, " +
                    "NrRelatedChanges, RelatedChange, CIName_CBy, CIType_CBy, CISubtype_CBy, SComp_CBy)" +
                    "FROM '%s'" +
                    "WITH (FORMAT csv, HEADER 1, DELIMITER ';')", Configuration.prefixes[2]));
            if (fraction < 1) {
                int tsz = Configuration.getTableSize("IncidentStage", conn);
                populate.executeUpdate("DELETE FROM IncidentStage WHERE IncidentID NOT IN (SELECT IncidentID FROM " +
                        "IncidentStage ORDER BY IncidentID LIMIT " + Math.round(tsz * fraction) + ")");
            }
        }
        if (checkIfEmpty("InteractionStage")) {
            populate.executeUpdate(String.format("COPY InteractionStage(" +
                    "CIName, CIType, CISubtype, SComp, InteractionID, Status, Impact, Urgency, Priority, " +
                    "Category, KMNumber, OpenTimeFirstTouch, CloseTime, ClosureCode, FirstCallResolution, HandleTimeSecs, " +
                    "RelatedIncident)" +
                    "FROM '%s'" +
                    "WITH (FORMAT csv, HEADER 1, DELIMITER ';')", Configuration.prefixes[3]));
            if (fraction < 1) {
                int tsz = Configuration.getTableSize("InteractionStage", conn);
                populate.executeUpdate("DELETE FROM InteractionStage WHERE InteractionID NOT IN (SELECT InteractionID " +
                        "FROM InteractionStage ORDER BY InteractionID LIMIT " + Math.round(tsz * fraction) + ")");
            }
        }
        if (checkIfEmpty("IncidentActivityStage")) {
            populate.executeUpdate(String.format("COPY IncidentActivityStage(" +
                    "IncidentID, DateStamp, IncidentActivityNumber, IncidentActivityType, AssignmentGroup, KMNumber, " +
                    "InteractionID)" +
                    "FROM '%s'" +
                    "WITH (FORMAT csv, HEADER 1, DELIMITER ';')", Configuration.prefixes[1]));
            if (fraction < 1) {
                populate.executeUpdate("DELETE FROM IncidentActivityStage \n" +
                        "WHERE IncidentID NOT IN (SELECT IncidentID FROM IncidentStage) OR " +
                        "InteractionID NOT IN (SELECT InteractionID FROM InteractionStage)");
            }
        }
        populate.close();
        showTable("IncidentStage");
        showTable("InteractionStage");
        showTable("IncidentActivityStage");
    }

    private static void createStagingTables() throws SQLException {
        Statement createTB = conn.createStatement();
        createTB.executeUpdate("CREATE TABLE IF NOT EXISTS IncidentStage (" +
                "IncidentID CHAR(9), " +
                "Status VARCHAR(16), " +
                "Impact SMALLINT , " +
                "Urgency VARCHAR(12) , " +
                "Priority SMALLINT , " +
                "Category VARCHAR(32), " +
                "AlertStatus CHAR(6), " +
                "NrReassignments SMALLINT , " +
                "OpenTime VARCHAR(20) , " +
                "ReopenTime VARCHAR(20) , " +
                "ResolvedTime VARCHAR(20) , " +
                "CloseTime VARCHAR(20)    , " +
                "HandleTimeHours VARCHAR(12), " +
                "ClosureCode VARCHAR(32), " +
                "NrRelatedInteractions SMALLINT, " +
                "RelatedInteraction VARCHAR(11), " +
                "NrRelatedIncidents SMALLINT, " +
                "NrRelatedChanges SMALLINT, " +
                "RelatedChange VARCHAR(11), " +
                "CIName_aff CHAR(9), " +
                "CIType_aff VARCHAR(20), " +
                "CISubtype_aff VARCHAR(64), " +
                "CIName_CBy CHAR(9), " +
                "CIType_CBy VARCHAR(20), " +
                "CISubtype_CBy VARCHAR(64), " +
                "SComp_aff CHAR(9), " +
                "SComp_CBy CHAR(9), " +
                "KMNumber CHAR(9), " +
                "PRIMARY KEY (IncidentID));");
        createTB.executeUpdate("CREATE TABLE IF NOT EXISTS InteractionStage (" +
                "InteractionID CHAR(9), " +
                "Status VARCHAR(13), " +
                "Impact smallint, " +
                "Urgency VARCHAR(12), " +
                "Priority smallint, " +
                "Category VARCHAR(32), " +
                "OpenTimeFirstTouch VARCHAR(20), " +
                "CloseTime VARCHAR(20), " +
                "ClosureCode VARCHAR(30), " +
                "FirstCallResolution CHAR(1), " +
                "HandleTimeSecs smallint, " +
                "RelatedIncident VARCHAR(11), " +
                "CIName CHAR(9), " +
                "CIType VARCHAR(20), " +
                "CISubtype VARCHAR(64), " +
                "SComp CHAR(9), " +
                "KMNumber CHAR(9), " +
                "PRIMARY KEY (InteractionID));");
        createTB.executeUpdate("CREATE TABLE IF NOT EXISTS IncidentActivityStage (" +
                "IncidentActivityNumber CHAR(11), " +
                "IncidentID CHAR(9), " +
                "DateStamp VARCHAR(20), " +
                "IncidentActivityType VARCHAR(32), " +
                "AssignmentGroup CHAR (8), " +
                "KMNumber CHAR(9), " +
                "InteractionID CHAR(9), " +
                "PRIMARY KEY (IncidentActivityNumber));");
        createTB.close();
    }

    private static boolean checkIfEmpty(String tableName) throws SQLException {
        return checkIfEmpty(tableName, conn);
    }

    public static boolean checkIfEmpty(String tableName, Connection conn) throws SQLException {
        Statement checkEmpty = conn.createStatement();
        ResultSet resultSet1 = checkEmpty.executeQuery(String.format("SELECT CASE " +
                "         WHEN EXISTS (SELECT * FROM %s LIMIT 1) THEN 1" +
                "         ELSE 0 " +
                "       END", tableName));
        int result;
        if (!resultSet1.next())
            throw new SQLException();
        else {
            result = resultSet1.getInt("case");
        }
        checkEmpty.close();
        if (result == 0) {
            return true;
        } else if (result == 1) {
            return false;
        } else {
            throw new SQLException();
        }
    }

    @Override
    public void close() throws Exception {
        if (conn != null)
            conn.close();
    }
}