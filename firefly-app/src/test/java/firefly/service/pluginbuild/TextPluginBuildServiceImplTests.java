package firefly.service.pluginbuild;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import firefly.constant.BuildStatus;
import firefly.dao.pluginbuild.ITextPluginBuildDao;
import firefly.service.pluginbuild.impl.TextPluginBuildServiceImpl;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class TextPluginBuildServiceImplTests {

    @Mock
    private ITextPluginBuildDao textPluginBuildDao;

    @InjectMocks
    private TextPluginBuildServiceImpl textPluginBuildService;

    @Test
    void returnsMappedJobBuildID() {
        when(textPluginBuildDao.getJobBuildIDByPluginBuildID(70L)).thenReturn(50L);

        assertEquals(50L, textPluginBuildService.getJobBuildID(70L));
    }

    @Test
    void rejectsMissingJobBuildMapping() {
        when(textPluginBuildDao.getJobBuildIDByPluginBuildID(70L)).thenReturn(null);

        assertThrows(IllegalStateException.class, () -> textPluginBuildService.getJobBuildID(70L));
    }

    @Test
    void startPluginBuildOnlyMarksTheBuildRunning() {
        when(textPluginBuildDao.updatePluginBuildStatus(70L, BuildStatus.RUNNING, 0)).thenReturn(1);

        textPluginBuildService.startPluginBuild(70L, 0);

        verify(textPluginBuildDao).updatePluginBuildStatus(70L, BuildStatus.RUNNING, 0);
    }

    @Test
    void startPluginBuildFailsWhenTheAttemptDoesNotMatch() {
        when(textPluginBuildDao.updatePluginBuildStatus(70L, BuildStatus.RUNNING, 1)).thenReturn(0);

        assertThrows(
            IllegalStateException.class, () -> textPluginBuildService.startPluginBuild(70L, 1));
    }
}
