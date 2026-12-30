package boxcrew;
import com.terraformersmc.modmenu.api.*;
public final class MenuLink implements ModMenuApi {
    @Override public ConfigScreenFactory<?> getModConfigScreenFactory(){return Panel::new;}
}
