package report;

import database.BaseConnector;
import database.StudentChooseSystem;
import database.objects.Faculty;
import database.objects.Group;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Повна перевірка всіх полів для генерації документів про освіту.
 * Перевіряє: ПІБ (укр/англ), дати (формат), попередню освіту, дані диплома.
 */
public class ProblemStudentsReporter {

    private static final BaseConnector connector = new BaseConnector();

    // SQL запити
    private static final String SQL_ANKETU =
            "SELECT P, I, B, p_en, i_en, b_en, Birth, SNomDokOsv, DateDokOsv, " +
                    "NameDokOsv, NavchZakl, NavchZaklEn, educationEdboId, personEdboId " +
                    "FROM anketu WHERE pass = ?";

    private static final String SQL_DODATOK =
            "SELECT ser_dyplom, nom_dyplom, topicU, topicE, release_date, NomDod " +
                    "FROM dodatok WHERE pass = ?";

    // Регулярний вираз для перевірки формату дати YYYY-MM-DD
    private static final Pattern DATE_PATTERN = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

    public static void main(String[] args) {
        // Фікс кодування консолі
        try {
            System.setOut(new PrintStream(System.out, true, "UTF-8"));
            System.setErr(new PrintStream(System.err, true, "UTF-8"));
        } catch (Exception ignored) {}

        Connection connection = connector.getConnection();
        if (connection == null) {
            System.err.println("[ПОМИЛКА] Не вдалося підключитися до БД.");
            return;
        }

        System.out.println("Збирання списку випускників...");
        StudentChooseSystem scs = new StudentChooseSystem();
        scs.chooseStudent();

        // Структура: [faculty, group, fullName, List<problems>]
        List<StudentProblem> problems = new ArrayList<>();

        for (Faculty faculty : scs.getFaculties()) {
            String facultyName = faculty.getFacultuName();
            System.out.println("\n=== " + facultyName + " ===");

            for (Group group : faculty.getGroupList()) {
                String groupName = group.getGroupName();
                for (String pass : group.getStudentList()) {
                    List<String> fieldProblems = checkAllFields(connection, pass);

                    if (!fieldProblems.isEmpty()) {
                        String fullName = getStudentFullName(connection, pass);
                        if (fullName == null || fullName.isEmpty()) {
                            fullName = "(ПІБ відсутній)";
                        }

                        System.out.println("  [" + groupName + "] " + fullName);
                        for (String problem : fieldProblems) {
                            System.out.println("    ⚠ " + problem);
                        }

                        problems.add(new StudentProblem(facultyName, groupName, fullName, fieldProblems));
                    }
                }
            }
        }

        writeFacultyFiles(problems);
        System.out.println("\nГотово. Проблемних студентів: " + problems.size());

        try { connection.close(); } catch (SQLException ignored) {}
    }

    /**
     * Повна перевірка всіх полів для одного студента.
     */
    private static List<String> checkAllFields(Connection conn, String pass) {
        List<String> problems = new ArrayList<>();

        // Перевірка anketu
        try (PreparedStatement ps = conn.prepareStatement(SQL_ANKETU)) {
            ps.setString(1, pass);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    problems.add("Відсутній запис у таблиці anketu");
                    return problems; // Більше нічого перевіряти не можна
                }

                // ПІБ українською
                String surnameUkr = rs.getString(1);
                String nameUkr = rs.getString(2);
                String middleUkr = rs.getString(3);
                if (isEmpty(surnameUkr)) problems.add("Відсутнє прізвище (укр)");
                if (isEmpty(nameUkr)) problems.add("Відсутнє ім'я (укр)");
                if (isEmpty(middleUkr)) problems.add("Відсутнє по батькові (укр)");

                // ПІБ англійською
                String surnameEng = rs.getString(4);
                String nameEng = rs.getString(5);
                String middleEng = rs.getString(6);
                if (isEmpty(surnameEng)) problems.add("Відсутнє прізвище (англ)");
                if (isEmpty(nameEng)) problems.add("Відсутнє ім'я (англ)");

                // Дата народження
                String birth = rs.getString(7);
                if (isEmpty(birth)) {
                    problems.add("Відсутня дата народження");
                } else if (!isValidDateFormat(birth)) {
                    problems.add("Дата народження має некоректний формат: " + birth);
                }

                // Попередня освіта
                String prevDiplomaNum = rs.getString(8);
                String prevDiplomaDate = rs.getString(9);
                String prevDiplomaName = rs.getString(10);
                String prevSchool = rs.getString(11);
                String prevSchoolEng = rs.getString(12);

                if (isEmpty(prevDiplomaNum)) problems.add("Відсутній номер попереднього документа");
                if (isEmpty(prevDiplomaDate)) {
                    problems.add("Відсутня дата попереднього документа");
                } else if (!isValidDateFormat(prevDiplomaDate)) {
                    problems.add("Дата попереднього документа має некоректний формат: " + prevDiplomaDate);
                }
                if (isEmpty(prevDiplomaName)) problems.add("Відсутня назва попереднього документа");
                if (isEmpty(prevSchool)) problems.add("Відсутній попередній навчальний заклад (укр)");
                if (isEmpty(prevSchoolEng)) problems.add("Відсутній попередній навчальний заклад (англ)");

                // ЄДЕБО ID
                String eduEdboId = rs.getString(13);
                String personEdboId = rs.getString(14);
                if (isEmpty(eduEdboId)) problems.add("Відсутній educationEdboId");
                if (isEmpty(personEdboId)) problems.add("Відсутній personEdboId");
            }
        } catch (SQLException e) {
            problems.add("SQL помилка при читанні anketu: " + e.getMessage());
        }

        // Перевірка dodatok
        try(PreparedStatement ps = conn.prepareStatement(SQL_DODATOK)) {
            ps.setString(1, pass);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    problems.add("Відсутній запис у таблиці dodatok");
                    return problems;
                }

                // Дані диплома
                String series = rs.getString(1);
                String number = rs.getString(2);
                String topicUkr = rs.getString(3);
                String topicEng = rs.getString(4);
                String releaseDate = rs.getString(5);
                String supplementNum = rs.getString(6);

                if (isEmpty(series)) problems.add("Відсутня серія диплома");
                if (isEmpty(number)) problems.add("Відсутній номер диплома");
                if (isEmpty(topicUkr)) problems.add("Відсутня тема диплома (укр)");
                if (isEmpty(topicEng)) problems.add("Відсутня тема диплома (англ)");

                if (isEmpty(releaseDate)) {
                    problems.add("Відсутня дата випуску диплома");
                } else if (!isValidDateFormat(releaseDate)) {
                    problems.add("Дата випуску диплома має некоректний формат: " + releaseDate);
                }

                if (isEmpty(supplementNum)) problems.add("Відсутній номер додатка до диплома");
            }
        } catch (SQLException e) {
            problems.add("SQL помилка при читанні dodatok: " + e.getMessage());
        }

        return problems;
    }

    /**
     * Отримує ПІБ студента для відображення в консолі.
     */
    private static String getStudentFullName(Connection conn, String pass) {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT P, I, B FROM anketu WHERE pass = ?")) {
            ps.setString(1, pass);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    String s = rs.getString(1);
                    String n = rs.getString(2);
                    String m = rs.getString(3);
                    String full = (nvl(s) + " " + nvl(n) + " " + nvl(m)).trim();
                    return full.isEmpty() ? null : full;
                }
            }
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return null;
    }

    private static boolean isEmpty(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static String nvl(String s) {
        return s == null ? "" : s.trim();
    }

    /**
     * Перевіряє, чи дата у форматі YYYY-MM-DD (10 символів).
     */
    private static boolean isValidDateFormat(String date) {
        if (date == null || date.length() < 10) return false;
        return DATE_PATTERN.matcher(date).matches();
    }

    /**
     * Запис результатів у файли за факультетами.
     */
    private static void writeFacultyFiles(List<StudentProblem> problems) {
        if (problems.isEmpty()) {
            System.out.println("Проблемних студентів не знайдено.");
            return;
        }

        Map<String, List<StudentProblem>> byFaculty = new LinkedHashMap<>();
        for (StudentProblem p : problems) {
            byFaculty.computeIfAbsent(p.faculty, k -> new ArrayList<>()).add(p);
        }

        File root = new File("problem_students");
        root.mkdirs();

        for (Map.Entry<String, List<StudentProblem>> entry : byFaculty.entrySet()) {
            String facultyName = entry.getKey();
            File facultyDir = new File(root, sanitize(facultyName));
            facultyDir.mkdirs();

            File file = new File(facultyDir, "problem_students.txt");

            try (BufferedWriter w = new BufferedWriter(
                    new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8))) {

                w.write('\uFEFF'); // BOM
                w.write("Проблемні студенти факультету: " + facultyName);
                w.newLine();
                w.write("==========================================================");
                w.newLine();
                w.newLine();

                // Групуємо за групами
                Map<String, List<StudentProblem>> byGroup = new LinkedHashMap<>();
                for (StudentProblem sp : entry.getValue()) {
                    byGroup.computeIfAbsent(sp.group, k -> new ArrayList<>()).add(sp);
                }

                for (Map.Entry<String, List<StudentProblem>> g : byGroup.entrySet()) {
                    w.write("Група: " + g.getKey());
                    w.newLine();
                    w.write("-------------------------------");
                    w.newLine();

                    for (StudentProblem sp : g.getValue()) {
                        w.write("  " + sp.fullName);
                        w.newLine();
                        for (String problem : sp.problems) {
                            w.write("    ⚠ " + problem);
                            w.newLine();
                        }
                        w.newLine();
                    }
                }

                System.out.println("✓ " + file.getAbsolutePath());
            } catch (IOException ex) {
                System.err.println("Помилка запису: " + file.getAbsolutePath());
                ex.printStackTrace();
            }
        }
    }

    private static String sanitize(String name) {
        String bad = "\\/:*?\"<>|";
        StringBuilder sb = new StringBuilder(name.length());
        for (char c : name.toCharArray())
            sb.append(bad.indexOf(c) >= 0 ? '_' : c);
        return sb.toString().trim();
    }

    /**
     * Допоміжний клас для зберігання інформації про проблемного студента.
     */
    private static class StudentProblem {
        String faculty;
        String group;
        String fullName;
        List<String> problems;

        StudentProblem(String faculty, String group, String fullName, List<String> problems) {
            this.faculty = faculty;
            this.group = group;
            this.fullName = fullName;
            this.problems = problems;
        }
    }
}