package top.hcode.hoj.edu;

import com.alibaba.excel.EasyExcel;
import com.fasterxml.jackson.databind.JsonNode;
import org.apache.shiro.authz.annotation.RequiresAuthentication;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import top.hcode.hoj.common.result.CommonResult;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

@RestController
@RequiresAuthentication
@RequestMapping("/api/edu/contest-paper/{cid}")
public class ContestPaperController {
    private final ContestPaperService service;
    private final PaperCodeService code;
    public ContestPaperController(ContestPaperService service,PaperCodeService code) {
        this.service=service;
        this.code=code;
    }
    @ExceptionHandler(EduException.class)
    public CommonResult<Void> error(EduException e) {return CommonResult.errorResponse(e.getMessage(),e.getStatus());}
    @GetMapping public CommonResult<?> state(@PathVariable long cid) {return CommonResult.successResponse(service.state(cid));}
    @PostMapping("/start") public CommonResult<?> start(@PathVariable long cid) {return CommonResult.successResponse(service.start(cid));}
    @PutMapping("/draft") public CommonResult<?> draft(@PathVariable long cid,@RequestBody JsonNode data) {return CommonResult.successResponse(service.save(cid,data,false));}
    @PostMapping("/submit") public CommonResult<?> submit(@PathVariable long cid,@RequestBody JsonNode data) {return CommonResult.successResponse(service.save(cid,data,true));}
    @GetMapping("/settings") public CommonResult<?> settings(@PathVariable long cid) {return CommonResult.successResponse(service.settings(cid));}
    @PutMapping("/settings") public CommonResult<?> settings(@PathVariable long cid,@RequestBody JsonNode data) {service.configure(cid,data);return CommonResult.successResponse();}
    @PostMapping("/results/{uid}/restart")
    public CommonResult<?> restart(@PathVariable long cid,@PathVariable String uid,@RequestParam long started) {
        service.reset(cid,uid,started);
        return CommonResult.successResponse();
    }
    @PostMapping("/clear-preview")
    public CommonResult<?> clearPreview(@PathVariable long cid) {
        service.clearPreview(cid);
        return CommonResult.successResponse();
    }
    @GetMapping("/code/{problem}")
    public CommonResult<?> codeStatus(@PathVariable long cid,@PathVariable String problem) {
        return CommonResult.successResponse(code.status(cid,problem));
    }
    @PostMapping("/code/{problem}")
    public CommonResult<?> submitCode(@PathVariable long cid,@PathVariable String problem,@RequestBody JsonNode data) {
        return CommonResult.successResponse(code.submit(cid,problem,data));
    }
    @PostMapping("/results/{uid}/grade")
    public CommonResult<?> grade(@PathVariable long cid,@PathVariable String uid,@RequestParam long started) {
        code.grade(cid,uid,started);
        return CommonResult.successResponse();
    }
    @PostMapping("/results/{uid}/publish")
    public CommonResult<?> publish(@PathVariable long cid,@PathVariable String uid,@RequestParam long started) {
        code.publish(cid,uid,started);
        return CommonResult.successResponse();
    }
    @GetMapping("/results") public CommonResult<?> results(@PathVariable long cid) {return CommonResult.successResponse(service.results(cid));}
    @GetMapping("/results/export")
    public ResponseEntity<byte[]> export(@PathVariable long cid) {
        List<List<Object>> rows=service.exportResults(cid);
        List<List<String>> headers=Arrays.asList("姓名","学校","班级","电话号码","分数")
                .stream().map(Collections::singletonList).collect(Collectors.toList());
        ByteArrayOutputStream workbook=new ByteArrayOutputStream();
        EasyExcel.write(workbook).head(headers).sheet("比赛成绩").doWrite(rows);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=\"contest-"+cid+"-results.xlsx\"")
                .cacheControl(CacheControl.noStore()).body(workbook.toByteArray());
    }
}
