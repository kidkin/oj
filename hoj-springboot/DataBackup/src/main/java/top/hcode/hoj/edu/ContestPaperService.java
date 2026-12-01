package top.hcode.hoj.edu;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.shiro.SecurityUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import top.hcode.hoj.common.exception.StatusForbiddenException;
import top.hcode.hoj.dao.contest.ContestEntityService;
import top.hcode.hoj.pojo.entity.contest.Contest;
import top.hcode.hoj.shiro.AccountProfile;
import top.hcode.hoj.validator.ContestValidator;
import top.hcode.hoj.validator.GroupValidator;

import java.util.*;

@Service
public class ContestPaperService {
    private enum Mode { AUTO, DEFERRED, EXPORT_ONLY }
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final ContestEntityService contests;
    private final ContestValidator access;
    private final GroupValidator groups;
    public ContestPaperService(JdbcTemplate db,ObjectMapper json,ContestEntityService contests,ContestValidator access,GroupValidator groups) {
        this.db=db; this.json=json; this.contests=contests; this.access=access; this.groups=groups;
    }
    AccountProfile actor() { return (AccountProfile)SecurityUtils.getSubject().getPrincipal(); }
    private boolean manager(Contest c, AccountProfile a) {
        return a!=null && (SecurityUtils.getSubject().hasRole("root") || a.getUid().equals(c.getUid())
                || (Boolean.TRUE.equals(c.getIsGroup()) && groups.isGroupRoot(a.getUid(),c.getGid())));
    }
    Contest contest(long id) {
        Contest c=contests.getById(id);
        if(c==null) throw new EduException(404,"比赛不存在");
        return c;
    }
    void requireManager(Contest c) {
        if(!manager(c,actor())) throw new EduException(403,"仅比赛管理员可管理试卷与成绩");
    }
    void admission(Contest c) {
        AccountProfile a=actor();
        if(manager(c,a)) return;
        if(a==null || !Boolean.TRUE.equals(c.getVisible())) throw new EduException(403,"请登录并进入已开放的比赛");
        if(Boolean.TRUE.equals(c.getIsGroup()) && !groups.isGroupMember(a.getUid(),c.getGid())) throw new EduException(403,"仅本团队成员可参加");
        if(Boolean.TRUE.equals(c.getOpenAccountLimit()) && !access.validateAccountRule(c.getAccountLimitRule(),a.getUsername())) throw new EduException(403,"此账号不在参赛范围内");
        try { access.validateJudgeAuth(c,a.getUid()); } catch(StatusForbiddenException e) { throw new EduException(403,"请先在比赛首页验证密码"); }
    }
    private JsonNode parse(String s) {
        try { return json.readTree(s); } catch(Exception e) { throw new IllegalStateException("试卷记录格式错误",e); }
    }
    private int count(String sql,Object... args) { return db.queryForObject(sql,Integer.class,args); }
    private Map<String,Object> config(long cid) {
        List<Map<String,Object>> rows=db.queryForList("SELECT minutes,questions FROM edu_contest_paper WHERE cid=?",cid);
        return rows.isEmpty()?null:rows.get(0);
    }
    private void lockContest(long cid) {
        db.queryForObject("SELECT id FROM contest WHERE id=? FOR UPDATE",Long.class,cid);
    }
    // Keep fixed-time native contests on their original path.
    public void guard(long cid, boolean writing) throws StatusForbiddenException {
        if(cid<=0 || count("SELECT COUNT(*) FROM edu_contest_paper WHERE cid=?",cid)==0) return;
        Contest c=contest(cid);
        AccountProfile a=actor();
        if(!writing && manager(c,a)) return;
        if(a==null) throw new StatusForbiddenException("请登录并从比赛首页开始答题");
        String sql="SELECT (submitted_at IS NULL AND ends_at>NOW(3)) FROM edu_paper_attempt WHERE cid=? AND uid=?";
        List<Integer> states=db.queryForList(sql+(writing?" FOR UPDATE":""),Integer.class,cid,a.getUid());
        if(states.isEmpty()) throw new StatusForbiddenException("请先在比赛首页点击开始比赛");
        if(writing && states.get(0)==0) throw new StatusForbiddenException("已经交卷或个人答题时间已到");
    }
    public boolean deferred(long cid) {
        return count("SELECT EXISTS(SELECT 1 FROM edu_paper_deferred WHERE cid=?)",cid)>0;
    }
    private Mode mode(long cid) {
        return exportOnly(cid) ? Mode.EXPORT_ONLY : deferred(cid) ? Mode.DEFERRED : Mode.AUTO;
    }
    boolean exportOnly(long cid) {
        return count("SELECT EXISTS(SELECT 1 FROM edu_paper_export_only WHERE cid=?)",cid)>0;
    }
    public boolean deferredProblem(long pid) {
        return count("SELECT EXISTS(SELECT 1 FROM contest_problem cp JOIN edu_paper_deferred d ON d.cid=cp.cid WHERE cp.pid=?)",pid)>0;
    }
    Map<String,Object> deferredGrade(long cid,String uid,long started) {
        return db.queryForMap("SELECT CASE WHEN g.published_at IS NOT NULL THEN 'PUBLISHED' "+
                "WHEN g.cid IS NULL THEN 'WAITING' WHEN COALESCE(s.errors,0)>0 THEN 'ERROR' "+
                "WHEN COALESCE(s.pending,0)>0 THEN 'RUNNING' ELSE 'GRADED' END AS status, COALESCE(s.score,0) AS score "+
                "FROM (SELECT ? AS cid) c LEFT JOIN edu_paper_grade g ON g.cid=c.cid AND g.uid=? AND g.attempt_key=? "+
                "LEFT JOIN (SELECT SUM(grade_state='ERROR') AS errors,SUM(grade_state='QUEUED') AS pending,SUM(score) AS score "+
                "FROM edu_paper_code WHERE cid=? AND uid=? AND attempt_key=?) s ON 1=1",
                cid,uid,started,cid,uid,started);
    }
    public boolean paperOnly(long pid) {
        return count("SELECT COUNT(*) FROM contest_problem cp JOIN edu_contest_paper p ON p.cid=cp.cid WHERE cp.pid=?",pid)>0;
    }
    public JsonNode settings(long cid) {
        requireManager(contest(cid));
        Map<String,Object> p=config(cid);
        ObjectNode out=json.createObjectNode();
        out.put("minutes",p==null?0:(int)p.get("minutes"));
        out.set("questions",p==null?json.createArrayNode():parse((String)p.get("questions")));
        out.put("mode",mode(cid).name());
        out.put("deferred",deferred(cid));
        out.put("canClearPreview",canClearPreview(cid));
        out.put("locked",count("SELECT EXISTS(SELECT 1 FROM edu_paper_attempt WHERE cid=?) OR EXISTS(SELECT 1 FROM edu_paper_retake WHERE cid=?)",cid,cid)>0);
        return out;
    }
    private boolean canClearPreview(long cid) {
        String uid=actor().getUid();
        return count("SELECT EXISTS(SELECT 1 FROM edu_paper_attempt WHERE cid=? AND uid=?) "+
                "AND NOT EXISTS(SELECT 1 FROM edu_paper_attempt WHERE cid=? AND uid<>?) "+
                "AND NOT EXISTS(SELECT 1 FROM edu_paper_retake WHERE cid=?)",cid,uid,cid,uid,cid)>0;
    }

    @Transactional
    public void clearPreview(long cid) {
        requireManager(contest(cid));
        lockContest(cid);
        String uid=actor().getUid();
        if(attempt(cid,uid,true)==null || !canClearPreview(cid))
            throw new EduException(409,"只能清除自己的试答，且当前不能有学生答卷");
        db.update("DELETE FROM edu_paper_code WHERE cid=? AND uid=?",cid,uid);
        db.update("DELETE FROM edu_paper_grade WHERE cid=? AND uid=?",cid,uid);
        db.update("DELETE FROM contest_record WHERE cid=? AND uid=?",cid,uid);
        db.update("DELETE FROM edu_paper_attempt WHERE cid=? AND uid=?",cid,uid);
    }

    @Transactional
    public void configure(long cid,JsonNode data) {
        Contest c=contest(cid); requireManager(c); lockContest(cid);
        if(count("SELECT EXISTS(SELECT 1 FROM edu_paper_attempt WHERE cid=?) OR EXISTS(SELECT 1 FROM edu_paper_retake WHERE cid=?)",cid,cid)>0) throw new EduException(409,"已有学生开考，试卷与计时已锁定");
        int minutes=data.path("minutes").asInt(-1);
        if(minutes<0 || minutes>10080 || minutes*60000L>=c.getEndTime().getTime()-c.getStartTime().getTime()) throw new EduException(400,"个人时长必须短于比赛开放时段");
        JsonNode qs=data.path("questions");
        if(!qs.isArray() || qs.size()>250 || qs.toString().length()>500000) throw new EduException(400,"请上传最多 250 个题项的 JSON 数组");
        Set<String> ids=new HashSet<>();
        for(JsonNode q:qs) {
            String id=q.path("id").asText(""),type=q.path("type").asText("");
            if(!id.matches("[A-Za-z0-9_-]{1,40}") || !ids.add(id) || q.path("label").asText("").trim().isEmpty()
                    || q.path("label").asText().length()>4000 || !Arrays.asList("choice","blank","info").contains(type)) throw new EduException(400,"题项需要唯一编号、题干和有效题型");
            if(type.equals("info")) continue;
            int points=q.path("points").asInt(-1);
            JsonNode keys=q.path("keys"),options=q.path("options");
            if(points<0 || points>1000 || !keys.isArray() || keys.size()==0 || keys.size()>100) throw new EduException(400,"请填写分值和参考答案："+id);
            if(type.equals("choice") && (!options.isArray() || options.size()<2 || options.size()>26 || keys.size()!=1)) throw new EduException(400,"单选题需要 2 至 26 个选项和一个正确选项："+id);
            for(JsonNode key:keys) {
                if(!key.isTextual() || key.asText().trim().isEmpty() || key.asText().length()>1000) throw new EduException(400,"参考答案无效："+id);
                if(type.equals("choice") && (!key.asText().matches("[A-Z]") || key.asText().charAt(0)-'A'>=options.size())) throw new EduException(400,"正确选项超出范围："+id);
            }
            if(type.equals("choice")) for(JsonNode op:options) if(!op.isTextual() || op.asText().trim().isEmpty()) throw new EduException(400,"选项不可为空："+id);
        }
        Mode mode;
        try {
            mode=Mode.valueOf(data.path("mode").asText(data.path("deferred").asBoolean(false) ? "DEFERRED" : "AUTO"));
        } catch (IllegalArgumentException e) {
            throw new EduException(400,"请选择有效的比赛类型");
        }
        boolean compileOnly=mode!=Mode.AUTO;
        if(compileOnly && count("SELECT EXISTS(SELECT 1 FROM contest_problem cp JOIN problem p ON p.id=cp.pid WHERE cp.cid=? AND (p.is_remote=1 OR p.type<>1))",cid)>0)
            throw new EduException(400,"仅编译赛制要求使用本地 OI 编程题");
        if(minutes==0 && qs.size()==0 && !compileOnly) db.update("DELETE FROM edu_contest_paper WHERE cid=?",cid);
        else db.update("INSERT INTO edu_contest_paper(cid,minutes,questions) VALUES(?,?,?) ON DUPLICATE KEY UPDATE minutes=VALUES(minutes),questions=VALUES(questions)",cid,minutes,qs.toString());
        if(compileOnly) db.update("INSERT IGNORE INTO edu_paper_deferred(cid) VALUES(?)",cid);
        else db.update("DELETE FROM edu_paper_deferred WHERE cid=?",cid);
        if(mode==Mode.EXPORT_ONLY) db.update("INSERT IGNORE INTO edu_paper_export_only(cid) VALUES(?)",cid);
        else db.update("DELETE FROM edu_paper_export_only WHERE cid=?",cid);
    }
    Map<String,Object> attempt(long cid,String uid,boolean lock) {
        List<Map<String,Object>> rows=db.queryForList("SELECT UNIX_TIMESTAMP(started_at)*1000 AS started,UNIX_TIMESTAMP(ends_at)*1000 AS deadline,submitted_at IS NOT NULL AS finished, answers,revision FROM edu_paper_attempt WHERE cid=? AND uid=?"+(lock?" FOR UPDATE":""),cid,uid);
        return rows.isEmpty()?null:rows.get(0);
    }
    long now() {return db.queryForObject("SELECT UNIX_TIMESTAMP(NOW(3))*1000",Long.class);}
    boolean closed(Map<String,Object> a,long time) {
        return number(a.get("deadline"))<=time || truth(a.get("finished"));
    }
    private long number(Object v) {return ((Number)v).longValue();}
    private boolean truth(Object v) {return v instanceof Boolean?(boolean)v:number(v)!=0;}
    private long cutoff(Contest c,int mins) {return c.getEndTime().getTime()-mins*60000L;}
    private ArrayNode publicItems(JsonNode qs) {
        ArrayNode arr=json.createArrayNode();
        for(JsonNode q:qs) {
            ObjectNode o=arr.addObject();
            for(String key:new String[]{"id","type","label","options","points"}) if(q.has(key)) o.set(key,q.get(key));
        }
        return arr;
    }
    private int writtenScore(JsonNode qs,JsonNode answers) {
        int score=0;
        for(JsonNode q:qs) if(!q.path("type").asText().equals("info")) {
            String v=answers.path(q.path("id").asText()).asText("").trim();
            for(JsonNode key:q.path("keys")) if(key.asText().trim().equals(v)) {score+=q.path("points").asInt();break;}
        }
        return score;
    }
    private int programScore(long cid,String uid) {
        return db.queryForObject("SELECT COALESCE(SUM(best),0) FROM (SELECT MAX(score) AS best FROM contest_record WHERE cid=? AND uid=? GROUP BY pid) scores",Integer.class,cid,uid);
    }
    private List<Map<String,Object>> programs(long cid,String uid) {
        return db.queryForList("SELECT cp.display_id AS id,cp.display_title AS title," +
                "IF(p.type=1,p.io_score,NULL) AS points,COALESCE(r.attempts,0) AS submissions,r.score " +
                "FROM contest_problem cp JOIN problem p ON p.id=cp.pid " +
                "LEFT JOIN (SELECT cpid,COUNT(*) AS attempts,MAX(score) AS score FROM contest_record " +
                "WHERE cid=? AND uid=? GROUP BY cpid) r ON r.cpid=cp.id " +
                "WHERE cp.cid=? ORDER BY cp.display_id",cid,uid,cid);
    }
    private List<Map<String,Object>> deferredPrograms(long cid,String uid,long started,boolean published) {
        List<Map<String,Object>> rows=db.queryForList("SELECT cp.display_id AS id,cp.display_title AS title,p.io_score AS points, "+
                "COALESCE(s.submissions,0) AS submissions,COALESCE(s.compiled,0) AS compiled,s.score "+
                "FROM contest_problem cp JOIN problem p ON p.id=cp.pid "+
                "LEFT JOIN (SELECT cpid,COUNT(*) AS submissions,SUM(compile_state='PASSED') AS compiled,MAX(score) AS score "+
                "FROM edu_paper_code WHERE cid=? AND uid=? AND attempt_key=? GROUP BY cpid) s ON s.cpid=cp.id "+
                "WHERE cp.cid=? ORDER BY cp.display_id",cid,uid,started,cid);
        for(Map<String,Object> row:rows) {
            if(!published) row.remove("score");
            else if(row.get("score")==null) row.put("score",0);
        }
        return rows;
    }
    public ObjectNode state(long cid) {
        ObjectNode out=json.createObjectNode();
        Map<String,Object> p=config(cid);
        out.put("enabled",p!=null);
        if(p==null) return out;
        Contest c=contest(cid); admission(c);
        int mins=(int)p.get("minutes");
        long t=now();
        Mode mode=mode(cid);
        boolean deferred=mode!=Mode.AUTO;
        out.put("deferred",deferred);
        out.put("exportOnly",mode==Mode.EXPORT_ONLY);
        out.put("now",t).put("minutes",mins).put("open",c.getStartTime().getTime()).put("lastStart",cutoff(c,mins));
        String uid=actor().getUid();
        Map<String,Object> a=attempt(cid,uid,false);
        if(a==null) {
            out.put("retake",count("SELECT EXISTS(SELECT 1 FROM edu_paper_retake WHERE cid=? AND uid=?)",cid,uid)>0);
            return out;
        }
        JsonNode qs=parse((String)p.get("questions")),answers=parse((String)a.remove("answers"));
        out.set("attempt",json.valueToTree(a));out.set("questions",publicItems(qs));out.set("answers",answers);
        long started=number(a.get("started"));
        boolean finished=closed(a,t);
        out.put("closed",finished);
        if(mode==Mode.EXPORT_ONLY) {
            out.set("programs",json.valueToTree(deferredPrograms(cid,uid,started,false)));
        } else if(deferred) {
            Map<String,Object> grade=deferredGrade(cid,uid,started);
            boolean published="PUBLISHED".equals(grade.get("status"));
            out.put("published",published);
            out.set("programs",json.valueToTree(deferredPrograms(cid,uid,started,published)));
            if(published) out.put("writtenScore",writtenScore(qs,answers)).put("programScore",(int)number(grade.get("score")));
        } else {
            out.set("programs",json.valueToTree(programs(cid,uid)));
            if(finished) out.put("writtenScore",writtenScore(qs,answers)).put("programScore",programScore(cid,uid));
        }
        return out;
    }
    @Transactional
    public JsonNode start(long cid) {
        Contest c=contest(cid); admission(c); lockContest(cid);
        if(attempt(cid,actor().getUid(),true)!=null) return state(cid);
        Map<String,Object> p=config(cid);
        if(p==null) throw new EduException(404,"本场未启用试卷");
        int mins=(int)p.get("minutes");long t=now();
        if(t<c.getStartTime().getTime() || t>=cutoff(c,mins)) throw new EduException(403,"当前不在允许开始的时段内");
        long end=mins>0?t+mins*60000L:c.getEndTime().getTime();
        String uid=actor().getUid();
        int revision=count("SELECT COALESCE(MAX(revision)+1,0) FROM edu_paper_retake WHERE cid=? AND uid=?",cid,uid);
        db.update("INSERT INTO edu_paper_attempt(cid,uid,started_at,ends_at,answers,revision) VALUES(?,?,FROM_UNIXTIME(?/1000.0),FROM_UNIXTIME(?/1000.0),'{}',?)",cid,uid,t,end,revision);
        return state(cid);
    }
    @Transactional
    public JsonNode save(long cid,JsonNode data,boolean finish) {
        Contest c=contest(cid); admission(c);
        Map<String,Object> a=attempt(cid,actor().getUid(),true);
        if(a==null) throw new EduException(409,"答题会话已变更，请重新载入试卷");
        if(closed(a,now())) throw new EduException(403,"已经交卷或答题时间已到");
        if(data.path("revision").asInt(-1)!=number(a.get("revision"))) throw new EduException(409,"其他页面已保存，请重新载入试卷");
        JsonNode answers=data.path("answers"),qs=parse((String)config(cid).get("questions"));
        if(!answers.isObject() || answers.size()>qs.size()) throw new EduException(400,"答案格式错误");
        ObjectNode clean=json.createObjectNode();List<String> missing=new ArrayList<>();
        for(JsonNode q:qs) {
            String id=q.get("id").asText(),v=answers.path(id).asText("").trim();
            if(v.length()>1000 || (!v.isEmpty() && q.get("type").asText().equals("choice") && (!v.matches("[A-Z]") || v.charAt(0)-'A'>=q.get("options").size()))) throw new EduException(400,"答案无效："+q.get("label").asText());
            if(v.isEmpty()) missing.add(q.get("label").asText());
            else clean.put(id,v);
        }
        if(finish && !missing.isEmpty()) throw new EduException(400,"尚未作答："+String.join("、",missing));
        int changed=db.update("UPDATE edu_paper_attempt SET answers=?,revision=revision+1"+(finish?",submitted_at=NOW(3)":"")+" WHERE cid=? AND uid=? AND submitted_at IS NULL AND ends_at>NOW(3)",clean.toString(),cid,actor().getUid());
        if(changed!=1) throw new EduException(403,"个人答题时间已到");
        return state(cid);
    }
    @Transactional
    public void reset(long cid,String uid,long started) {
        Contest c=contest(cid);
        requireManager(c);
        lockContest(cid);
        Map<String,Object> p=config(cid);
        if(p==null) throw new EduException(404,"本场未启用试卷");
        if(now()>=cutoff(c,(int)p.get("minutes"))) throw new EduException(409,"最晚开考时间已过，无法重新开考");
        Map<String,Object> a=attempt(cid,uid,true);
        if(a==null || number(a.get("started"))!=started) throw new EduException(409,"该学生的答卷已变更，请刷新列表");
        Mode mode=mode(cid);
        int oldProgramScore=mode==Mode.EXPORT_ONLY ? 0 : mode==Mode.DEFERRED
                ? (int)number(deferredGrade(cid,uid,started).get("score")) : programScore(cid,uid);
        // Keep judges and their source code for staff. Detach only these submissions from the official contest scores.
        db.update("INSERT INTO edu_paper_retake(cid,uid,reset_by,started_at,ends_at,submitted_at,answers,revision,program_score) " +
                "SELECT cid,uid,?,started_at,ends_at,submitted_at,answers,revision,? " +
                "FROM edu_paper_attempt WHERE cid=? AND uid=?",actor().getUid(),oldProgramScore,cid,uid);
        Long id=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
        db.update("INSERT INTO edu_paper_retired_submission(submit_id,retake_id) " +
                "SELECT submit_id,? FROM contest_record WHERE cid=? AND uid=?",id,cid,uid);
        db.update("DELETE FROM contest_record WHERE cid=? AND uid=?",cid,uid);
        db.update("DELETE FROM edu_paper_attempt WHERE cid=? AND uid=?",cid,uid);
    }

    public List<Map<String,Object>> results(long cid) {
        requireManager(contest(cid));
        Map<String,Object> p=config(cid); if(p==null) return Collections.emptyList();
        JsonNode qs=parse((String)p.get("questions"));
        List<Map<String,Object>> rows=db.queryForList("SELECT a.uid,u.username,UNIX_TIMESTAMP(a.started_at)*1000 AS started,UNIX_TIMESTAMP(a.ends_at)*1000 AS deadline,UNIX_TIMESTAMP(a.submitted_at)*1000 AS submitted,a.answers FROM edu_paper_attempt a JOIN user_info u ON u.uuid=a.uid WHERE a.cid=? ORDER BY a.started_at",cid);
        Map<String,Map<String,Object>> students=new LinkedHashMap<>();
        Mode mode=mode(cid);
        for(Map<String,Object> r:rows) {
            String uid=(String)r.get("uid");
            if(mode==Mode.EXPORT_ONLY) formatResult(r,qs,0);
            else if(mode==Mode.DEFERRED) {
                Map<String,Object> grade=deferredGrade(cid,uid,number(r.get("started")));
                formatResult(r,qs,(int)number(grade.get("score")));
                r.put("gradeStatus",grade.get("status"));
            } else formatResult(r,qs,programScore(cid,uid));
            students.put(uid,r);
        }
        List<Map<String,Object>> history=db.queryForList("SELECT h.id,h.uid,u.username,UNIX_TIMESTAMP(h.started_at)*1000 AS started," +
                "UNIX_TIMESTAMP(h.reset_at)*1000 AS resetAt,h.answers,h.program_score AS programScore " +
                "FROM edu_paper_retake h JOIN user_info u ON u.uuid=h.uid WHERE h.cid=? ORDER BY h.id DESC",cid);
        Map<String,List<Map<String,Object>>> past=new LinkedHashMap<>();
        for(Map<String,Object> r:history) {
            String uid=(String)r.get("uid");
            if(!students.containsKey(uid)) {
                Map<String,Object> pending=new LinkedHashMap<>();
                pending.put("uid",uid);
                pending.put("username",r.get("username"));
                students.put(uid,pending);
            }
            formatResult(r,qs,mode==Mode.EXPORT_ONLY ? 0 : (int)number(r.get("programScore")));
            past.computeIfAbsent(uid,k->new ArrayList<>()).add(r);
        }
        for(Map.Entry<String,Map<String,Object>> student:students.entrySet()) {
            student.getValue().put("history",past.getOrDefault(student.getKey(),Collections.emptyList()));
        }
        return new ArrayList<>(students.values());
    }
    @Transactional(readOnly=true)
    public List<List<Object>> exportResults(long cid) {
        requireManager(contest(cid));
        Map<String,Object> paper=config(cid);
        if(paper==null) return Collections.emptyList();
        JsonNode questions=parse((String)paper.get("questions"));
        Mode mode=mode(cid);
        List<Map<String,Object>> attempts=db.queryForList(
                "SELECT a.uid,u.username,u.realname,u.school,a.answers,UNIX_TIMESTAMP(a.started_at)*1000 AS started " +
                "FROM edu_paper_attempt a JOIN user_info u ON u.uuid=a.uid WHERE a.cid=? " +
                "AND (a.submitted_at IS NOT NULL OR a.ends_at<=NOW(3)) ORDER BY a.started_at,a.uid",cid);
        List<List<Object>> rows=new ArrayList<>();
        for(Map<String,Object> attempt:attempts) {
            JsonNode answers=parse((String)attempt.get("answers"));
            String uid=(String)attempt.get("uid");
            String name=infoValue(questions,answers,"name","姓名","名字","真实姓名");
            if(name.isEmpty()) name=Objects.toString(attempt.get("realname"),"").trim();
            if(name.isEmpty()) name=(String)attempt.get("username");
            String school=infoValue(questions,answers,"school","学校","就读学校","学校名称");
            if(school.isEmpty()) school=Objects.toString(attempt.get("school"),"");
            String className=infoValue(questions,answers,"class","班级","所在班级");
            String phone=infoValue(questions,answers,"contact","电话号码","手机号","手机号码","联系方式","联系电话","电话");
            int written=writtenScore(questions,answers);
            Integer score=written;
            if(mode==Mode.AUTO) score=written+programScore(cid,uid);
            if(mode==Mode.DEFERRED) {
                Map<String,Object> grade=deferredGrade(cid,uid,number(attempt.get("started")));
                String status=(String)grade.get("status");
                score="GRADED".equals(status) || "PUBLISHED".equals(status) ? written+(int)number(grade.get("score")) : null;
            }
            rows.add(Arrays.asList(name,school,className,phone,score));
        }
        return rows;
    }
    private String infoValue(JsonNode questions,JsonNode answers,String id,String... labels) {
        String result="";
        for(JsonNode question:questions) {
            if(!"info".equals(question.path("type").asText())) continue;
            String key=question.path("id").asText();
            String value=answers.path(key).asText("").trim();
            if(value.isEmpty()) continue;
            if(key.equalsIgnoreCase(id)) return value;
            String label=question.path("label").asText().trim();
            for(String prefix:labels) if(result.isEmpty() && (label.equals(prefix) ||
                    label.startsWith(prefix+"（") || label.startsWith(prefix+"(") || label.startsWith(prefix+"："))) result=value;
        }
        return result;
    }
    private void formatResult(Map<String,Object> row,JsonNode questions,int programScore) {
        JsonNode answers=parse((String)row.remove("answers"));
        Map<String,String> details=new LinkedHashMap<>();
        for(JsonNode q:questions) {
            details.put(q.get("label").asText(),answers.path(q.get("id").asText()).asText(""));
        }
        row.put("programScore",programScore);
        row.put("details",details);
        row.put("writtenScore",writtenScore(questions,answers));
    }
}
