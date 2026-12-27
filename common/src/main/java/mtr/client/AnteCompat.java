package mtr.client;

public final class AnteCompat {

	private static Boolean installed;

	private static Boolean mtr34;

	private AnteCompat() {
	}

	public static boolean isInstalled() {
		if (installed == null) {
			try {
				Class.forName("cn.zbx1425.mtrsteamloco.render.rail.RailRenderDispatcher");
				installed = true;
			} catch (ClassNotFoundException | LinkageError e) {
				installed = false;
			}
		}
		return installed;
	}

	public static boolean isMtr34() {
		if (mtr34 == null) {
			boolean found = false;
			for (final String name : new String[]{"forge.cn.zbx1425.mtrsteamloco.Main", "fabric.cn.zbx1425.mtrsteamloco.Main"}) {
				try {
					Class.forName(name);
					found = true;
					break;
				} catch (ClassNotFoundException | LinkageError ignored) {
				}
			}
			mtr34 = found;
		}
		return mtr34;
	}
}
