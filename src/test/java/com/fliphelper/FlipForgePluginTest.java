package com.fliphelper;

import net.runelite.client.RuneLite;
import net.runelite.client.externalplugins.ExternalPluginManager;

public class FlipForgePluginTest
{
	public static void main(String[] args) throws Exception
	{
		ExternalPluginManager.loadBuiltin(FlippingHelperPlugin.class);
		RuneLite.main(new String[]{"--developer-mode"});
	}
}
