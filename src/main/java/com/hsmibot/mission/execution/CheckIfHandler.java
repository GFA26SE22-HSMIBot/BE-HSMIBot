package com.hsmibot.mission.execution;

import com.hsmibot.mission.entity.MissionStep;
import com.hsmibot.workflow.dto.WorkflowDtos.StepView;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import java.util.*;
import java.util.regex.Pattern;

/** Compares a prior step output with a literal (same operators as the Robot Agent) and branches forward. No expression evaluation. */
@Component @RequiredArgsConstructor
public class CheckIfHandler implements BackendStepHandler {
    private static final Set<String> KEYS=Set.of("schemaVersion","leftOperand","operator","rightOperand","onTrue","onFalse");
    private static final Set<String> OPERATORS=Set.of("EQ","NE","GT","GTE","LT","LTE","IN","NOT_IN");
    private static final Pattern STEP_REF=Pattern.compile("steps\\.(\\d+)\\.output(\\.[A-Za-z_][A-Za-z0-9_]*)+");
    private static final Pattern PATH=Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*");
    private final JsonMapper json;
    public String type(){return "CONDITION";}
    public String action(){return "CHECK_IF";}

    public List<String> validate(StepView step,List<StepView> sequence){
        var problems=StepChecks.common(step);var c=StepChecks.config(step);StepChecks.allowed(c,KEYS,problems);
        int index=-1;
        for(int i=0;i<sequence.size();i++)if(Objects.equals(sequence.get(i).stepId(),step.stepId()))index=i;
        var earlier=index<0?List.<StepView>of():sequence.subList(0,index);
        var later=index<0?List.<StepView>of():sequence.subList(index+1,sequence.size());
        var left=StepChecks.text(c,"leftOperand",200,true,problems);
        if(left!=null){
            var ref=STEP_REF.matcher(left);
            if(ref.matches()){if(earlier.stream().noneMatch(s->ref.group(1).equals(String.valueOf(s.stepId()))))problems.add("leftOperand phải tham chiếu Step đứng trước.");}
            else if(left.startsWith("steps.")||!PATH.matcher(left).matches())problems.add("leftOperand phải là tên field hoặc steps.<stepId>.output.<field>.");
        }
        var operator=StepChecks.text(c,"operator",8,true,problems);
        if(operator!=null&&!OPERATORS.contains(operator))problems.add("operator phải là một trong "+new TreeSet<>(OPERATORS)+".");
        if(!c.containsKey("rightOperand"))problems.add("rightOperand là bắt buộc.");
        else if(operator!=null)rightProblem(operator,c.get("rightOperand")).ifPresent(problems::add);
        for(var key:List.of("onTrue","onFalse")){
            var target=StepChecks.text(c,key,255,true,problems);
            if(target!=null&&!BranchTarget.keyword(target)&&BranchTarget.find(target,later)<0)
                problems.add(key+" phải là CONTINUE, END, FAIL hoặc đúng một Step phía sau (tên hoặc step:<stepId>).");
        }
        return problems;
    }
    private static Optional<String> rightProblem(String operator,Object right){
        boolean number=right instanceof Number n&&Double.isFinite(n.doubleValue());
        boolean scalar=right instanceof String||right instanceof Boolean||number;
        return switch(operator){
            case "GT","GTE","LT","LTE"->number?Optional.empty():Optional.of("rightOperand của "+operator+" phải là số.");
            case "IN","NOT_IN"->right instanceof String||(right instanceof List<?> l&&l.stream().allMatch(x->x instanceof String||x instanceof Boolean||(x instanceof Number n&&Double.isFinite(n.doubleValue()))))
                ?Optional.empty():Optional.of("rightOperand của "+operator+" phải là chuỗi hoặc mảng giá trị.");
            default->scalar?Optional.empty():Optional.of("rightOperand phải là chuỗi, số hoặc boolean.");
        };
    }

    public Outcome execute(MissionStep step,StepView view,MissionContext context){
        var c=StepChecks.config(view);String reference=(String)c.get("leftOperand");String operator=(String)c.get("operator");
        var left=context.resolve(reference).orElseThrow(()->new IllegalArgumentException("CONDITION_OPERAND_NOT_FOUND: "+reference));
        boolean met=compare(left,operator,json.valueToTree(c.get("rightOperand")));
        String next=(String)c.get(met?"onTrue":"onFalse");
        var output=json.createObjectNode().put("action","CHECK_IF").put("condition_met",met).put("next",next).toString();
        return new Outcome(true,output,null,next);
    }
    static boolean compare(JsonNode left,String operator,JsonNode right){
        switch(operator){
            case "EQ": return equal(left,right);
            case "NE": return !equal(left,right);
            case "GT","GTE","LT","LTE":{
                if(!finite(left)||!finite(right))throw new IllegalArgumentException("CONDITION_TYPE_MISMATCH: "+operator+" cần hai số hữu hạn.");
                int order=left.decimalValue().compareTo(right.decimalValue());
                return switch(operator){case "GT"->order>0;case "GTE"->order>=0;case "LT"->order<0;default->order<=0;};
            }
            default:{
                boolean found;
                if(right.isArray()){found=false;for(var item:right)if(equal(left,item)){found=true;break;}}
                else if(right.isTextual()){
                    if(!left.isTextual())throw new IllegalArgumentException("CONDITION_TYPE_MISMATCH: "+operator+" với chuỗi cần toán hạng trái là chuỗi.");
                    found=right.asText().contains(left.asText());
                }else throw new IllegalArgumentException("CONDITION_TYPE_MISMATCH: "+operator+" cần chuỗi hoặc mảng.");
                return "IN".equals(operator)==found;
            }
        }
    }
    /** JSON booleans and numbers stay distinct; numbers compare by value (1 == 1.0). */
    private static boolean equal(JsonNode a,JsonNode b){
        if(a.isNumber()&&b.isNumber())return finite(a)&&finite(b)&&a.decimalValue().compareTo(b.decimalValue())==0;
        return a.equals(b);
    }
    private static boolean finite(JsonNode n){return n.isNumber()&&(!n.isFloatingPointNumber()||Double.isFinite(n.doubleValue()));}
}
