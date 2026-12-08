package dev.presoul.streamline;
final class TrackerListTest {
    public static void main(String[] args) {
        eq("",TrackerList.normalize("garbage\nfile:///etc/passwd\nhttps://user:pass@host/announce\n/relative\n"));
        eq("udp://host:80/announce,https://other.test/announce",TrackerList.normalize("udp://host:80/announce\r\n\r\nhttps://other.test/announce\nudp://host:80/announce"));
        StringBuilder list=new StringBuilder();
        for(int i=0;i<48;i++)list.append("https://host.test/").append(i).append("\n");
        if(TrackerList.normalize(list.toString()).split(",").length!=32)throw new AssertionError("limit");
        System.out.println("Tracker list assertions passed");
    }
    private static void eq(String a,String b){if(!a.equals(b))throw new AssertionError("Unexpected list: "+b);}
}
