package com.delcyon.capo.webapp.servlets;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;

import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.security.PermissionTree;
import com.delcyon.capo.security.SecurityService;
import com.delcyon.capo.server.ApiCalls;
import com.delcyon.capo.server.CapoServer;
import com.google.gson.ExclusionStrategy;
import com.google.gson.FieldAttributes;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;

/**
 * /api: what the pages do, for agents and MCPs, as JSON. An API user (Admin > Users) sends one of its tokens -
 * <pre>curl -H "Authorization: Bearer capo_..." https://&lt;server&gt;/api/clients</pre>
 * - and each call acts as that user: their roles, on their servers, checked as the page checks a person. GET /api lists
 * the calls, grouped as the permission tree, each with the permission it takes and the page that does the same.
 */
public class ApiServlet extends HttpServlet
{
    private static final long serialVersionUID = 1L;
    private transient ApiCalls calls;
    private transient Gson gson;

    private synchronized ApiCalls calls()
    {
        if (calls == null)
        {
            calls = new ApiCalls((CapoServer) CapoApplication.getApplication());
            //plain values out: never the XML documents, raw bytes or live connections some objects hold
            gson = new GsonBuilder().setPrettyPrinting().serializeNulls().disableHtmlEscaping().addSerializationExclusionStrategy(new ExclusionStrategy()
            {
                @Override
                public boolean shouldSkipField(FieldAttributes field)
                {
                    Class<?> type = field.getDeclaredClass();
                    return field.hasModifier(java.lang.reflect.Modifier.PRIVATE) || org.w3c.dom.Node.class.isAssignableFrom(type) || type == byte[].class || Thread.class.isAssignableFrom(type) || java.util.concurrent.Future.class.isAssignableFrom(type) || Process.class.isAssignableFrom(type) || java.io.Closeable.class.isAssignableFrom(type);
                }

                @Override
                public boolean shouldSkipClass(Class<?> type)
                {
                    return false;
                }
            }).create();
        }
        return calls;
    }

    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException
    {
        handle("GET", request, response);
    }

    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException
    {
        handle("POST", request, response);
    }

    private void handle(String method, HttpServletRequest httpRequest, HttpServletResponse response) throws IOException
    {
        ApiCalls calls = calls();
        String from = httpRequest.getRemoteAddr().replaceAll("^\\[|\\]$", "");
        String path = "/api" + (httpRequest.getPathInfo() == null ? "" : httpRequest.getPathInfo());
        path = path.replaceFirst("/+$", "");
        SecurityService.User user;
        try
        {
            SecurityService security = ((CapoServer) CapoApplication.getApplication()).getSecurityService();
            String authorization = httpRequest.getHeader("Authorization");
            user = authorization != null && authorization.startsWith("Bearer ") ? security.authenticate(authorization.substring(7).trim(), from) : null;
            if (user == null)
            {
                response.setHeader("WWW-Authenticate", "Bearer realm=\"capo\"");
                send(response, 401, Map.of("error", "This takes an API user's token: Authorization: Bearer capo_... (Admin > Users makes API users and their tokens)"));
                return;
            }
            ApiCalls.Request request = new ApiCalls.Request();
            request.user = user.name;
            request.from = from;
            httpRequest.getParameterMap().forEach((name, values) -> request.query.put(name, values.length == 0 ? "" : values[0]));
            if (method.equals("POST"))
            {
                String body = new String(httpRequest.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                if (body.isBlank() == false)
                {
                    request.body = JsonParser.parseString(body).getAsJsonObject();
                }
            }
            if (path.equals("/api") && method.equals("GET"))
            {
                send(response, 200, catalog(user.name));
                return;
            }
            ApiCalls.Call call = calls.find(method, path, request);
            if (call == null)
            {
                send(response, 404, Map.of("error", "There's no " + method + " " + path + ": GET /api lists the calls"));
                return;
            }
            Object result = security.as(user.name, () -> calls.call(call, request));
            CapoApplication.logger.log(method.equals("GET") ? Level.FINE : Level.INFO, user.name + " (api [" + from + "]): " + method + " " + path);
            send(response, 200, Map.of("result", result == null ? "done" : result));
        }
        catch (SecurityException refused)
        {
            CapoApplication.logger.log(Level.INFO, "Refused " + method + " " + path + " from " + from + ": " + refused.getMessage());
            send(response, 403, Map.of("error", String.valueOf(refused.getMessage())));
        }
        catch (IllegalArgumentException | IllegalStateException | com.google.gson.JsonParseException wrong)
        {
            send(response, 400, Map.of("error", String.valueOf(wrong.getMessage())));
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "API " + method + " " + path + " from " + from + " failed", exception);
            send(response, 500, Map.of("error", String.valueOf(exception.getMessage())));
        }
    }

    /** the calls, grouped by the permission tree's nodes, each with whether this user may make it somewhere */
    private Map<String, Object> catalog(String user) throws Exception
    {
        CapoServer server = (CapoServer) CapoApplication.getApplication();
        PermissionTree tree = server.getPermissionTree();
        Map<String, Object> catalog = new LinkedHashMap<String, Object>();
        catalog.put("user", user);
        catalog.put("about", "Each call is something a page does, under the same permission, on the servers your roles name. Send your token as Authorization: Bearer <token>; a POST's values go in a JSON body.");
        List<Object> groups = new ArrayList<Object>();
        groups.add(group("Any user", "", calls().getCalls().stream().filter(call -> call.node.equals(ApiCalls.ANY_USER)).toList()));
        for (PermissionTree.Node node : tree.all())
        {
            //the task leaves are under their kind's branch: one entry for all of them
            if (node.path.startsWith(com.delcyon.capo.security.Permission.TASKS + "/") == false)
            {
                List<ApiCalls.Call> exactly = calls().getCalls().stream().filter(call -> call.node.equals(node.path) || node.path.equals(com.delcyon.capo.security.Permission.TASKS) && call.node.equals(ApiCalls.TASK)).toList();
                if (exactly.isEmpty() == false)
                {
                    groups.add(group(label(tree, node.path), node.path, exactly));
                }
            }
        }
        catalog.put("calls", groups);
        return catalog;
    }

    private Map<String, Object> group(String label, String node, List<ApiCalls.Call> calls)
    {
        Map<String, Object> group = new LinkedHashMap<String, Object>();
        group.put("permission", label);
        group.put("node", node.equals(com.delcyon.capo.security.Permission.TASKS) ? node + "/<kind>/<task>" : node);
        List<Object> shown = new ArrayList<Object>();
        for (ApiCalls.Call call : calls)
        {
            Map<String, Object> one = new LinkedHashMap<String, Object>();
            one.put("call", call.method + " " + call.path);
            one.put("does", call.about);
            one.put("page", call.page);
            shown.add(one);
        }
        group.put("calls", shown);
        return group;
    }

    /** Servers > Packages > Reboot */
    private String label(PermissionTree tree, String path)
    {
        List<String> labels = new ArrayList<String>();
        String partial = "";
        for (String part : path.split("/"))
        {
            partial = partial.isEmpty() ? part : partial + "/" + part;
            PermissionTree.Node node = tree.find(partial);
            labels.add(node == null ? part : node.label);
        }
        return String.join(" > ", labels);
    }

    private void send(HttpServletResponse response, int status, Object body) throws IOException
    {
        calls();
        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        response.setHeader("Cache-Control", "no-store");
        response.getWriter().write(gson.toJson(body));
    }
}
