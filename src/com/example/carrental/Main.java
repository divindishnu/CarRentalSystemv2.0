package com.example.carrental;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

public class Main {
    private static final String DB_URL = "jdbc:sqlite:rental_database.db";
    // In-memory session storage. A real app would use a database or cache like Redis.
    private static final Map<String, Session> sessions = new ConcurrentHashMap<>();

    // Session object to store user data
    public record Session(int userId, String username, String role) {}

    public static void main(String[] args) throws IOException {
        initializeDatabase();

        int port = 8080;
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        
        // Static file handlers
        server.createContext("/style.css", new StaticFileHandler("resources/style.css", "text/css"));
        server.createContext("/images/", new ImageFileHandler());

        // Page and action handlers
        server.createContext("/", new RootHandler());
        server.createContext("/login", new LoginHandler());
        server.createContext("/register", new RegisterHandler());
        server.createContext("/logout", new LogoutHandler());
        server.createContext("/rent", new RentHandler());
        server.createContext("/admin", new AdminHandler());
        
        server.setExecutor(null);
        System.out.println("🚗 Car Rental Server with Login started! Access it here: http://localhost:" + port);
        server.start();
    }

    // --- DATABASE METHODS ---
    private static void initializeDatabase() {
        try (Connection conn = DriverManager.getConnection(DB_URL); Statement stmt = conn.createStatement()) {
            // Users table: stores username, hashed password, and role (customer/admin)
            String usersTableSql = "CREATE TABLE IF NOT EXISTS users (\n"
                                 + " id INTEGER PRIMARY KEY AUTOINCREMENT,\n"
                                 + " username TEXT UNIQUE NOT NULL,\n"
                                 + " password_hash TEXT NOT NULL,\n"
                                 + " role TEXT NOT NULL DEFAULT 'customer'\n"
                                 + ");";
            stmt.execute(usersTableSql);

            // Bookings table: now includes a user_id to link to the users table
            String bookingsTableSql = "CREATE TABLE IF NOT EXISTS bookings (\n"
                                    + " id INTEGER PRIMARY KEY AUTOINCREMENT,\n"
                                    + " user_id INTEGER NOT NULL,\n" // MODIFIED
                                    + " customer_name TEXT NOT NULL,\n"
                                    + " car_type TEXT NOT NULL,\n"
                                    + " rental_days INTEGER NOT NULL,\n"
                                    + " total_cost REAL NOT NULL,\n"
                                    + " booking_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,\n"
                                    + " FOREIGN KEY (user_id) REFERENCES users (id)\n"
                                    + ");";
            stmt.execute(bookingsTableSql);
            System.out.println("Database initialized successfully.");
        } catch (SQLException e) {
            System.out.println("Error initializing database: " + e.getMessage());
        }
    }
    
    // --- UTILITY METHODS ---
    // Parses form data from a POST request body
    private static Map<String, String> parseFormData(String formData) throws UnsupportedEncodingException {
        Map<String, String> params = new HashMap<>();
        if (formData != null && !formData.isEmpty()) {
            for (String pair : formData.split("&")) {
                int idx = pair.indexOf("=");
                if (idx > 0) {
                    String key = URLDecoder.decode(pair.substring(0, idx), "UTF-8");
                    String value = URLDecoder.decode(pair.substring(idx + 1), "UTF-8");
                    params.put(key, value);
                }
            }
        }
        return params;
    }

    // Gets the current user's session from their browser cookie
    private static Optional<Session> getSession(HttpExchange exchange) {
        String cookieHeader = exchange.getRequestHeaders().getFirst("Cookie");
        if (cookieHeader != null) {
            for (String cookie : cookieHeader.split(";")) {
                cookie = cookie.trim();
                if (cookie.startsWith("session_token=")) {
                    String token = cookie.substring("session_token=".length());
                    return Optional.ofNullable(sessions.get(token));
                }
            }
        }
        return Optional.empty();
    }

    // Sends a simple redirect response to the browser
    private static void sendRedirect(HttpExchange exchange, String location) throws IOException {
        exchange.getResponseHeaders().set("Location", location);
        exchange.sendResponseHeaders(302, -1); // 302 is the HTTP code for redirect
    }

    // Generic response sender
    private static void sendResponse(HttpExchange exchange, int statusCode, String contentType, byte[] responseBytes) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType + "; charset=UTF-8");
        exchange.sendResponseHeaders(statusCode, responseBytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(responseBytes);
        }
    }

    // --- HTTP HANDLERS ---

    // Handles serving static files like CSS
    static class StaticFileHandler implements HttpHandler {
        private final String filePath;
        private final String contentType;

        public StaticFileHandler(String filePath, String contentType) {
            this.filePath = filePath;
            this.contentType = contentType;
        }

        @Override
        public void handle(HttpExchange exchange) throws IOException {
            Path path = Paths.get(filePath);
            if (Files.exists(path)) {
                byte[] response = Files.readAllBytes(path);
                sendResponse(exchange, 200, contentType, response);
            } else {
                sendResponse(exchange, 404, "text/plain", "404 Not Found".getBytes());
            }
        }
    }

    // Handles serving images
    static class ImageFileHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            String requestPath = exchange.getRequestURI().getPath();
            String filePath = "resources" + requestPath;
            Path path = Paths.get(filePath);

            if (Files.exists(path) && !Files.isDirectory(path)) {
                String mimeType = Files.probeContentType(path);
                if (mimeType == null) mimeType = "application/octet-stream";
                byte[] response = Files.readAllBytes(path);
                sendResponse(exchange, 200, mimeType, response);
            } else {
                sendResponse(exchange, 404, "text/plain", "404 Not Found".getBytes());
            }
        }
    }

    // Handles the main page, dynamically changing the header based on login status
    static class RootHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            Optional<Session> sessionOpt = getSession(exchange);
            String headerHtml;

            if (sessionOpt.isPresent()) {
                Session session = sessionOpt.get();
                String adminLink = "customer".equals(session.role()) ? "" : " | <a href='/admin'>Admin Dashboard</a>";
                headerHtml = String.format(
                    "<div class='header'><h1>Welcome, %s! 🚗</h1><p>Select your perfect ride. %s | <a href='/logout'>Logout</a></p></div>",
                    session.username(), adminLink);
            } else {
                 headerHtml = "<div class='header'><h1>Prestige Wheels 🚗</h1><p>Please <a href='/login'>Login</a> or <a href='/register'>Register</a> to continue.</p></div>";
            }
            
            String content = new String(Files.readAllBytes(Paths.get("resources/index.html")));
            content = content.replace("{{HEADER}}", headerHtml);
            sendResponse(exchange, 200, "text/html", content.getBytes());
        }
    }

    // Handles user registration
    static class RegisterHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if ("GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                // Serve the registration page
                Path path = Paths.get("resources/register.html");
                sendResponse(exchange, 200, "text/html", Files.readAllBytes(path));
                return;
            }

            if ("POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                String body = new BufferedReader(new InputStreamReader(exchange.getRequestBody(), StandardCharsets.UTF_8)).lines().collect(Collectors.joining("\n"));
                Map<String, String> params = parseFormData(body);
                String username = params.get("username");
                String password = params.get("password");

                if (username == null || password == null || username.isEmpty() || password.isEmpty()) {
                    sendResponse(exchange, 400, "text/plain", "Username and password cannot be empty".getBytes());
                    return;
                }
                
                // For the first user registered with the name 'admin', give them the admin role.
                String role = "customer";
                boolean isAdmin = false;
                try (Connection conn = DriverManager.getConnection(DB_URL); 
                     Statement stmt = conn.createStatement();
                     ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM users")) {
                    if (rs.next() && rs.getInt(1) == 0 && "admin".equalsIgnoreCase(username)) {
                        role = "admin";
                        isAdmin = true;
                    }
                } catch(SQLException e) {
                    // ignore
                }


                String hashedPassword = PasswordUtils.hashPassword(password);
                String sql = "INSERT INTO users(username, password_hash, role) VALUES(?, ?, ?)";

                try (Connection conn = DriverManager.getConnection(DB_URL);
                     PreparedStatement pstmt = conn.prepareStatement(sql)) {
                    pstmt.setString(1, username);
                    pstmt.setString(2, hashedPassword);
                    pstmt.setString(3, role);
                    pstmt.executeUpdate();
                    
                    if (isAdmin) System.out.println("Admin user created: " + username);

                    sendRedirect(exchange, "/login");
                } catch (SQLException e) {
                    if (e.getMessage().contains("SQLITE_CONSTRAINT_UNIQUE")) {
                        sendResponse(exchange, 409, "text/plain", "Username already exists.".getBytes());
                    } else {
                        sendResponse(exchange, 500, "text/plain", "Database error.".getBytes());
                    }
                }
            }
        }
    }
    
    // Handles user login
    static class LoginHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if ("GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                // Serve the login page
                Path path = Paths.get("resources/login.html");
                sendResponse(exchange, 200, "text/html", Files.readAllBytes(path));
                return;
            }

            if ("POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                String body = new BufferedReader(new InputStreamReader(exchange.getRequestBody(), StandardCharsets.UTF_8)).lines().collect(Collectors.joining("\n"));
                Map<String, String> params = parseFormData(body);
                String username = params.get("username");
                String password = params.get("password");

                String sql = "SELECT id, password_hash, role FROM users WHERE username = ?";
                try (Connection conn = DriverManager.getConnection(DB_URL);
                     PreparedStatement pstmt = conn.prepareStatement(sql)) {
                    pstmt.setString(1, username);
                    ResultSet rs = pstmt.executeQuery();

                    if (rs.next()) {
                        String storedHash = rs.getString("password_hash");
                        if (PasswordUtils.verifyPassword(password, storedHash)) {
                            // Correct password, create session
                            String sessionToken = UUID.randomUUID().toString();
                            int userId = rs.getInt("id");
                            String role = rs.getString("role");
                            sessions.put(sessionToken, new Session(userId, username, role));

                            exchange.getResponseHeaders().add("Set-Cookie", "session_token=" + sessionToken + "; Path=/; HttpOnly");
                            sendRedirect(exchange, "/");
                        } else {
                            sendResponse(exchange, 401, "text/plain", "Invalid username or password.".getBytes());
                        }
                    } else {
                        sendResponse(exchange, 401, "text/plain", "Invalid username or password.".getBytes());
                    }
                } catch (SQLException e) {
                    sendResponse(exchange, 500, "text/plain", "Database error.".getBytes());
                }
            }
        }
    }
    
    // Handles user logout
    static class LogoutHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            Optional<Session> sessionOpt = getSession(exchange);
            sessionOpt.ifPresent(session -> {
                String cookieHeader = exchange.getRequestHeaders().getFirst("Cookie");
                if (cookieHeader != null) {
                    for (String cookie : cookieHeader.split(";")) {
                        if (cookie.trim().startsWith("session_token=")) {
                            String token = cookie.trim().substring("session_token=".length());
                            sessions.remove(token);
                        }
                    }
                }
            });
            // Expire the cookie in the browser
            exchange.getResponseHeaders().add("Set-Cookie", "session_token=; Path=/; HttpOnly; Max-Age=0");
            sendRedirect(exchange, "/login");
        }
    }

    // Handles booking a car, requires user to be logged in
    static class RentHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            Optional<Session> sessionOpt = getSession(exchange);
            if (sessionOpt.isEmpty()) {
                sendRedirect(exchange, "/login"); // Must be logged in to rent
                return;
            }
            Session session = sessionOpt.get();

            if ("POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                String body = new BufferedReader(new InputStreamReader(exchange.getRequestBody(), StandardCharsets.UTF_8)).lines().collect(Collectors.joining("\n"));
                Map<String, String> params = parseFormData(body);
                
                String carType = params.get("car");
                int days = Integer.parseInt(params.getOrDefault("days", "1"));
                
                double pricePerDay;
                switch (carType.toLowerCase()) {
                    case "sedan": pricePerDay = 2500.0; break;
                    case "suv": pricePerDay = 3500.0; break;
                    case "hatchback": pricePerDay = 2000.0; break;
                    case "sports": pricePerDay = 6000.0; break;
                    case "luxury": pricePerDay = 8000.0; break;
                    default: pricePerDay = 3000.0; break;
                }
                double totalCost = pricePerDay * days;

                String sql = "INSERT INTO bookings(user_id, customer_name, car_type, rental_days, total_cost) VALUES(?, ?, ?, ?, ?)";
                try (Connection conn = DriverManager.getConnection(DB_URL);
                     PreparedStatement pstmt = conn.prepareStatement(sql)) {
                    pstmt.setInt(1, session.userId());
                    pstmt.setString(2, session.username());
                    pstmt.setString(3, carType);
                    pstmt.setInt(4, days);
                    pstmt.setDouble(5, totalCost);
                    pstmt.executeUpdate();

                    String responseHtml = String.format(
                        "<html><head><title>Booking Confirmation</title><link rel='stylesheet' href='/style.css'></head>" +
                        "<body><div class='container confirmation'><h1>✅ Booking Successful!</h1>" +
                        "<p>Thank you, <strong>%s</strong>.</p>" +
                        "<p>You have rented a <strong>%s</strong> for <strong>%d</strong> days.</p>" +
                        "<p>Your total cost is: <strong>₹%.2f</strong>.</p>" +
                        "<a href='/'>Book Another Car</a>" +
                        "</div></body></html>",
                        session.username(), carType, days, totalCost);
                    
                    sendResponse(exchange, 200, "text/html", responseHtml.getBytes());
                } catch (SQLException e) {
                    sendResponse(exchange, 500, "text/plain", ("Database error: " + e.getMessage()).getBytes());
                }
            }
        }
    }
    // Admin dashboard to view all bookings. Requires admin role.
    static class AdminHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            Optional<Session> sessionOpt = getSession(exchange);
            if (sessionOpt.isEmpty() || !"admin".equals(sessionOpt.get().role())) {
                sendRedirect(exchange, "/login"); // Must be admin to view
                return;
            }
            
            String query = exchange.getRequestURI().getQuery();
            // Default to the bookings view if no specific view is requested
            String currentView = (query != null && query.contains("view=customers")) ? "customers" : "bookings";

            StringBuilder html = new StringBuilder(
                "<html><head><title>Admin Dashboard</title><link rel='stylesheet' href='/style.css'></head>" +
                "<body><div class='container' style='max-width: 1100px;'>" + 
                "<div class='header'><h1>📊 Admin Dashboard</h1><p><a href='/'>Back to Home</a> | <a href='/logout'>Logout</a></p></div>"
            );
            
            // --- ADMIN NAVIGATION ---
            // Style the active link differently to show the current view.
            html.append("<div class='admin-nav'>");
            html.append(String.format("<a href='/admin?view=bookings' class='%s'>View All Bookings</a>", "bookings".equals(currentView) ? "active" : ""));
            html.append(String.format("<a href='/admin?view=customers' class='%s'>View All Customers</a>", "customers".equals(currentView) ? "active" : ""));
            html.append("</div>");


            if ("customers".equals(currentView)) {
                // --- CUSTOMERS VIEW ---
                html.append("<h2>Registered Customers</h2>");
                html.append("<table class='admin-table'><tr><th>User ID</th><th>Username</th><th>Role</th></tr>");
                
                String usersSql = "SELECT id, username, role FROM users ORDER BY id ASC";
                try (Connection conn = DriverManager.getConnection(DB_URL);
                     Statement stmt = conn.createStatement();
                     ResultSet rs = stmt.executeQuery(usersSql)) {
                    
                    while (rs.next()) {
                        html.append("<tr>");
                        html.append("<td>").append(rs.getInt("id")).append("</td>");
                        html.append("<td>").append(escapeHtml(rs.getString("username"))).append("</td>");
                        html.append("<td>").append(escapeHtml(rs.getString("role"))).append("</td>");
                        html.append("</tr>");
                    }
                } catch (SQLException e) {
                    html.append("<tr><td colspan='3'>Error fetching data: ").append(escapeHtml(e.getMessage())).append("</td></tr>");
                }
                html.append("</table>");

            } else {
                // --- BOOKINGS VIEW (Default) ---
                html.append("<h2>Customer Bookings</h2>");
                html.append("<table class='admin-table'><tr><th>Booking ID</th><th>Customer</th><th>Car Type</th><th>Days</th><th>Total Cost</th><th>Booking Date</th></tr>");

                String bookingsSql = "SELECT id, customer_name, car_type, rental_days, total_cost, booking_time FROM bookings ORDER BY booking_time DESC";
                try (Connection conn = DriverManager.getConnection(DB_URL);
                     Statement stmt = conn.createStatement();
                     ResultSet rs = stmt.executeQuery(bookingsSql)) {
                    
                    while (rs.next()) {
                        html.append("<tr>");
                        html.append("<td>").append(rs.getInt("id")).append("</td>");
                        html.append("<td>").append(escapeHtml(rs.getString("customer_name"))).append("</td>");
                        html.append("<td>").append(escapeHtml(rs.getString("car_type"))).append("</td>");
                        html.append("<td>").append(rs.getInt("rental_days")).append("</td>");
                        html.append("<td>").append(String.format("₹%.2f", rs.getDouble("total_cost"))).append("</td>");
                        html.append("<td>").append(rs.getTimestamp("booking_time").toString().split("\\.")[0]).append("</td>");
                        html.append("</tr>");
                    }
                } catch (SQLException e) {
                    html.append("<tr><td colspan='6'>Error fetching data: ").append(escapeHtml(e.getMessage())).append("</td></tr>");
                }
                html.append("</table>");
            }

            html.append("</div></body></html>");
            sendResponse(exchange, 200, "text/html", html.toString().getBytes());
        }

        // A simple function to escape HTML special characters to prevent XSS.
        private String escapeHtml(String text) {
            if (text == null) return "";
            return text.replace("&", "&amp;")
                       .replace("<", "&lt;")
                       .replace(">", "&gt;")
                       .replace("\"", "&quot;")
                       .replace("'", "&#039;");
        }
    }
}