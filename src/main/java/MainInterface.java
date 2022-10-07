import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.util.Scanner;

public class MainInterface {
    public static void main(String[] args) {
        int done = 0;
        // Check if Neo4J is not running, and start it if so
//        System.getProperties().list(System.out);
//        System.exit(0);
        Configuration.startNeo4J();
        try(FileReader fr = new FileReader(Configuration.curStateFile)) {
            char[] buf = new char[1];
            fr.read(buf);
            done = Integer.parseInt(String.valueOf(buf[0]));
        } catch (IOException e) {
            e.printStackTrace();
        }
        while (true) {
            if (done == 0)
                System.out.print("What do you want to do(r : Reset / p : Preprocess / e : Exit)?");
            else if(done == 1)
                System.out.print("What do you want to do(r : Reset / t : Transform / e : Exit)?");
            else
                System.out.print("What do you want to do(r : Reset / v : Visualize / e : Exit)?");
            Scanner s = new Scanner(System.in);
            String result = s.next(".");
            s.nextLine();
            switch (result) {
                case "r":
                    Reset.run();
                    done = 0;
                    break;
                case "p":
                    if(done == 0) {
                        System.out.print("Enter a decimal number between 0 and 1 representing fraction of dataset to be used...");
                        String fracStr = s.nextLine();
                        if (!fracStr.matches("\\d*\\.\\d+|\\d+"))
                            continue;
                        float fracVal = 1;
                        if (!fracStr.isEmpty())
                            fracVal = Float.parseFloat(fracStr);
                        if (fracStr.equals("\n"))
                            PreProcess.run();
                        else
                            PreProcess.run(fracVal);
                        done = 1;
                    } else {
                        System.out.println("Invalid option 'p', please retry");
                    }
                    break;
                case "t":
                    if(done == 1) {
                        try (Transform transform = new Transform()) {
                            transform.doTransform();
                        } catch (Exception e) {
                            e.printStackTrace();
                        }
                        done = 2;
                    } else
                        System.out.println("Invalid option 't', please retry");
                    break;
                case "v":
                    if (done == 2) {
                        Visualization v = new Visualization();
                        v.createPage();
                        v.showPage();
                    } else
                        System.out.println("Invalid option 'v', please retry");
                    break;
                case "e":
                    Configuration.shutdownNeo4J();
                    try(FileWriter fw = new FileWriter(Configuration.curStateFile, false)) {
                        fw.write(String.valueOf(done));
                    } catch (IOException e) {
                        e.printStackTrace();
                    }
                    System.exit(0);
                default:
                    System.out.printf("Invalid option '%s', please retry%n", result);
            }
        }
    }
}
