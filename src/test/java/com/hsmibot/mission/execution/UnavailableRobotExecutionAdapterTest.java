package com.hsmibot.mission.execution;

import org.junit.jupiter.api.Test;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.workflow.service.StepCapabilityRegistry;
import static org.assertj.core.api.Assertions.*;

class UnavailableRobotExecutionAdapterTest {
    @Test void defaultPortNeverSimulatesHardwareSuccess(){
        var port=new UnavailableRobotExecutionAdapter().robotExecutionPort();
        assertThat(port.available(1L)).isFalse();
        assertThatThrownBy(()->port.dispatch(null)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("ROBOT_EXECUTION_UNAVAILABLE"));
        assertThatThrownBy(()->port.cancel(null)).isInstanceOf(ApiException.class);
    }
    @Test void businessCatalogDoesNotEnableUnimplementedOrBackendOwnedActions(){
        var registry=new StepCapabilityRegistry(new StepHandlerRegistry(java.util.List.of(new MoveToPointHandler())));assertThat(registry.catalog()).hasSize(12);
        assertThat(registry.catalog().stream().filter(c->c.executable()).toList()).singleElement().satisfies(c->assertThat(c.action()).isEqualTo("MOVE_TO_POINT"));
        assertThat(registry.catalog().stream().filter(c->c.type().equals("NOTIFY"))).allSatisfy(c->{assertThat(c.owner()).isEqualTo("BACKEND");assertThat(c.executable()).isFalse();});
        assertThatThrownBy(()->registry.requireExecutable("NOTIFY","PUSH_ALERT")).isInstanceOf(ApiException.class);
    }
}
