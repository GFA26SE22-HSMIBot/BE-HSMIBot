package com.hsmibot.mission.execution;

import com.hsmibot.workflow.dto.WorkflowDtos.StepView;
import java.util.List;

/** CHECK_IF targets: CONTINUE, END (complete, skipping the rest), FAIL, a later step's exact name, or step:&lt;definitionStepId&gt;. Jumps only go forward. */
public final class BranchTarget {
    public static final String CONTINUE="CONTINUE", END="END", FAIL="FAIL";
    private BranchTarget(){}
    public static boolean keyword(String target){return CONTINUE.equals(target)||END.equals(target)||FAIL.equals(target);}
    /** Index in {@code later} of the single step the target names; -1 when none or ambiguous. */
    public static int find(String target,List<StepView> later){
        int found=-1;
        for(int i=0;i<later.size();i++){
            var s=later.get(i);
            boolean match=target.startsWith("step:")?target.substring(5).equals(String.valueOf(s.stepId())):target.equals(s.name());
            if(match){if(found>=0)return -1;found=i;}
        }
        return found;
    }
}
