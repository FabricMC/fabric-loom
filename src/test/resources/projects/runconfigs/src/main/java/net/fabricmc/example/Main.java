package net.fabricmc.example;

import net.fabricmc.loader.impl.launch.knot.KnotServer;

public class Main {
	public static void main(String[] args) {
		System.out.println(System.getProperty("greeting") + " " + System.getProperty("name"));
		System.out.println(String.join(", ", args));
		KnotServer.main(args);
	}
}
